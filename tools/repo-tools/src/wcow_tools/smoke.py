"""Compose 冒烟检查模块。

通过 HTTP 与 MCP 协议对本地 Compose 环境做端到端冒烟验证：
初始化各 MCP 服务会话并核对工具数量、调用桩工具确认返回未实现错误、
检查平台健康接口以及 Web 首页事件节点数量。
"""

from __future__ import annotations

import json
import urllib.error
import urllib.request
from html.parser import HTMLParser
from typing import Any

# 冒烟客户端使用的 MCP 协议版本，与网关统一版本保持一致
MCP_PROTOCOL_VERSION = "2025-11-25"

# 传递 MCP 协议版本的请求头名称
MCP_PROTOCOL_HEADER = "MCP-Protocol-Version"


class _EventNodeCounter(HTMLParser):
    """统计 HTML 中带 ``data-event-type`` 属性的起始标签数量。

    用于验证 Web 首页渲染出的六类事件节点是否齐全。
    """

    def __init__(self) -> None:
        """初始化解析器并清零计数器。"""
        super().__init__()
        self.count = 0

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        """在遇到起始标签时检查属性并累加计数。

        参数：
            tag: 标签名（本场景未使用）。
            attrs: 标签属性名值对列表。
        """
        if any(name == "data-event-type" for name, _ in attrs):
            self.count += 1


def _parse_body(raw: str) -> dict[str, Any]:
    """解析 MCP 响应体，兼容 JSON 与 SSE 两种格式。

    参数：
        raw: HTTP 响应原始文本。
    返回：
        解析后的 JSON 对象；空响应体返回空字典。
    """
    if not raw.strip():
        return {}
    # SSE 响应可能包含多行 data:，取最后一条可解析为 JSON 的非空数据
    data_lines = [line[5:].strip() for line in raw.splitlines() if line.startswith("data:")]
    if data_lines:
        for line in reversed(data_lines):
            if not line:
                continue
            try:
                return json.loads(line)
            except json.JSONDecodeError:
                continue
    return json.loads(raw)


def mcp_post(
    base_url: str,
    service: str,
    payload: dict[str, Any],
    session_id: str | None,
    protocol_version: str | None = None,
) -> tuple[dict[str, Any], str | None]:
    """向网关发送一次 MCP JSON-RPC POST 请求。

    参数：
        base_url: 网关基础地址。
        service: 目标 MCP 服务标识。
        payload: JSON-RPC 请求体。
        session_id: 已有 MCP 会话 ID，初始化阶段可为 None。
        protocol_version: 已协商的 MCP 协议版本，请求时写入 MCP-Protocol-Version 请求头。
    返回：
        二元组 ``(解析后的响应体, 新的会话 ID)``；HTTP 错误时也会尽量解析响应体。
    """
    url = f"{base_url.rstrip('/')}/api/mcp/{service}"
    body = json.dumps(payload).encode("utf-8")
    headers = {
        "Content-Type": "application/json",
        "Accept": "application/json, text/event-stream",
    }
    if session_id:
        headers["Mcp-Session-Id"] = session_id
    if protocol_version:
        headers[MCP_PROTOCOL_HEADER] = protocol_version
    request = urllib.request.Request(url, data=body, headers=headers, method="POST")
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            raw = response.read().decode("utf-8")
            # 优先使用响应头返回的新会话 ID，否则沿用传入值
            new_session = response.headers.get("Mcp-Session-Id") or session_id
            return _parse_body(raw), new_session
    except urllib.error.HTTPError as error:
        raw = error.read().decode("utf-8", errors="replace")
        try:
            parsed = _parse_body(raw)
        except (json.JSONDecodeError, ValueError):
            # 响应体不是合法 JSON 时包装成统一错误结构返回
            parsed = {"error": {"code": error.code, "message": raw}}
        new_session = error.headers.get("Mcp-Session-Id") or session_id
        return parsed, new_session


def _initialize(base_url: str, service: str) -> tuple[str | None, str]:
    """与指定 MCP 服务完成初始化握手并校验协商版本。

    参数：
        base_url: 网关基础地址。
        service: 目标 MCP 服务标识。
    返回：
        二元组 ``(MCP 会话 ID, 协商后的协议版本)``，服务未下发会话 ID 时为 None。
    异常：
        RuntimeError: initialize 响应缺少 result 字段或协议版本不是统一版本时抛出。
    """
    payload = {
        "jsonrpc": "2.0",
        "id": 1,
        "method": "initialize",
        "params": {
            "protocolVersion": MCP_PROTOCOL_VERSION,
            "capabilities": {},
            "clientInfo": {"name": "wcow-smoke", "version": "0.1.0"},
        },
    }
    response, session_id = mcp_post(base_url, service, payload, None)
    result = response.get("result")
    if not isinstance(result, dict):
        raise RuntimeError(f"{service}: initialize failed: {response}")
    negotiated = result.get("protocolVersion")
    if negotiated != MCP_PROTOCOL_VERSION:
        raise RuntimeError(
            f"{service}: unexpected protocolVersion {negotiated!r},"
            f" expected {MCP_PROTOCOL_VERSION!r}"
        )
    # 发送 initialized 通知完成 MCP 握手，并携带协商版本请求头
    mcp_post(
        base_url,
        service,
        {"jsonrpc": "2.0", "method": "notifications/initialized"},
        session_id,
        negotiated,
    )
    return session_id, negotiated


def _list_tools(
    base_url: str, service: str, session_id: str | None, protocol_version: str
) -> list[dict[str, Any]]:
    """获取指定服务暴露的工具列表。

    参数：
        base_url: 网关基础地址。
        service: 目标 MCP 服务标识。
        session_id: 已建立的 MCP 会话 ID。
        protocol_version: 已协商的 MCP 协议版本。
    返回：
        ``tools/list`` 返回的工具定义列表。
    异常：
        RuntimeError: 响应缺少 result.tools 列表时抛出。
    """
    response, _ = mcp_post(
        base_url,
        service,
        {"jsonrpc": "2.0", "id": 2, "method": "tools/list", "params": {}},
        session_id,
        protocol_version,
    )
    result = response.get("result")
    if not isinstance(result, dict) or not isinstance(result.get("tools"), list):
        raise RuntimeError(f"{service}: tools/list failed: {response}")
    return result["tools"]


def _call_tool(
    base_url: str,
    service: str,
    session_id: str | None,
    protocol_version: str,
    name: str,
    arguments: dict[str, Any],
) -> dict[str, Any]:
    """调用指定 MCP 服务的单个工具。

    参数：
        base_url: 网关基础地址。
        service: 目标 MCP 服务标识。
        session_id: 已建立的 MCP 会话 ID。
        protocol_version: 已协商的 MCP 协议版本。
        name: 工具名。
        arguments: 工具入参字典。
    返回：
        JSON-RPC 响应中的 result 对象。
    异常：
        RuntimeError: 响应缺少 result 对象时抛出。
    """
    response, _ = mcp_post(
        base_url,
        service,
        {
            "jsonrpc": "2.0",
            "id": 3,
            "method": "tools/call",
            "params": {"name": name, "arguments": arguments},
        },
        session_id,
        protocol_version,
    )
    result = response.get("result")
    if not isinstance(result, dict):
        raise RuntimeError(f"{service}: tools/call failed: {response}")
    return result


def _http_get(url: str) -> tuple[int, str]:
    """发送简单 GET 请求并读取响应。

    参数：
        url: 完整请求地址。
    返回：
        二元组 ``(HTTP 状态码, 响应体文本)``。
    """
    request = urllib.request.Request(url, method="GET")
    with urllib.request.urlopen(request, timeout=30) as response:
        return response.status, response.read().decode("utf-8")


def run(gateway_url: str, platform_url: str, web_url: str) -> list[str]:
    """执行整套 Compose 冒烟检查。

    参数：
        gateway_url: 网关服务地址。
        platform_url: Java 平台服务地址。
        web_url: Web 前端地址。
    返回：
        所有失败项描述列表；全部通过时返回空列表。
    """
    failures: list[str] = []
    # 各 MCP 服务应暴露的工具数量基线
    expected_counts = {"mcp-code": 6, "mcp-intel": 3, "mcp-sandbox": 2}
    sessions: dict[str, tuple[str | None, str]] = {}
    for service, expected in expected_counts.items():
        try:
            session_id, negotiated = _initialize(gateway_url, service)
            sessions[service] = (session_id, negotiated)
            tools = _list_tools(gateway_url, service, session_id, negotiated)
            if len(tools) != expected:
                failures.append(f"{service}: expected {expected} tools, got {len(tools)}")
        except Exception as error:  # noqa: BLE001
            # 冒烟阶段需要收集所有失败项，不能因单个服务异常中断
            failures.append(f"{service}: {error}")
    try:
        code_session = sessions.get("mcp-code")
        result = _call_tool(
            gateway_url,
            "mcp-code",
            code_session[0] if code_session is not None else None,
            code_session[1] if code_session is not None else MCP_PROTOCOL_VERSION,
            "read_file",
            {"project_id": "p1", "path": "a.go"},
        )
        # 桩工具应以工具级错误返回 NOT_IMPLEMENTED
        if result.get("isError") is not True:
            failures.append("mcp-code read_file: expected isError=true")
        content = result.get("content") or []
        text = content[0].get("text", "") if content and isinstance(content[0], dict) else ""
        try:
            error_body = json.loads(text)
        except json.JSONDecodeError:
            error_body = {}
        if error_body.get("code") != "NOT_IMPLEMENTED":
            failures.append(f"mcp-code read_file: unexpected error body {text!r}")
    except Exception as error:  # noqa: BLE001
        failures.append(f"mcp-code read_file: {error}")
    try:
        status, body = _http_get(f"{platform_url.rstrip('/')}/api/health")
        if status != 200:
            failures.append(f"platform health: expected 200, got {status}")
        elif json.loads(body).get("status") != "ok":
            failures.append(f"platform health: unexpected body {body!r}")
    except Exception as error:  # noqa: BLE001
        failures.append(f"platform health: {error}")
    try:
        status, body = _http_get(web_url)
        if status != 200:
            failures.append(f"web: expected 200, got {status}")
        else:
            # 首页应渲染六类事件的 data-event-type 节点
            counter = _EventNodeCounter()
            counter.feed(body)
            if counter.count != 6:
                failures.append(f"web: expected 6 data-event-type nodes, got {counter.count}")
    except Exception as error:  # noqa: BLE001
        failures.append(f"web: {error}")
    return failures
