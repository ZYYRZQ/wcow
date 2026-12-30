"""mcp-intel 日志与追踪中间件测试。

覆盖健康检查与 MCP 协议请求的响应头回写、访问日志 JSON 字段与工具列表保持。
"""

from __future__ import annotations

import json
import logging
import re
from typing import Any

import pytest
from starlette.middleware import Middleware
from starlette.testclient import TestClient

from wcow_mcp_intel.app import build_server
from wcow_mcp_intel.logging_setup import configure_logging, resolve_log_level
from wcow_mcp_intel.middleware import TraceLogMiddleware

TIMESTAMP_PATTERN = re.compile(r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}\+08:00$")
UUID_PATTERN = re.compile(r"^[0-9a-f]{32}$")


def _client() -> TestClient:
    """构建挂载追踪中间件的测试客户端。"""
    app = build_server().http_app(middleware=[Middleware(TraceLogMiddleware)])
    return TestClient(app)


def _parse_logs(output: str) -> list[dict[str, Any]]:
    """解析捕获的 JSON 日志行。"""
    lines = [line for line in output.strip().splitlines() if line.strip()]
    assert lines, "expected log output"
    return [json.loads(line) for line in lines]


def _access_logs(output: str) -> list[dict[str, Any]]:
    """筛选访问日志条目。"""
    return [
        entry
        for entry in _parse_logs(output)
        if str(entry.get("message", "")).startswith("request completed ")
    ]


def test_p05_healthz_trace_headers_and_logs(capsys: pytest.CaptureFixture[str]) -> None:
    """验证健康检查响应头回写与 JSON 访问日志一致。"""
    configure_logging("mcp-intel")
    with _client() as client:
        first = client.get("/healthz")
        assert first.status_code == 200
        assert first.json() == {"status": "ok", "service": "mcp-intel"}
        first_trace = first.headers["X-Trace-Id"]
        assert UUID_PATTERN.match(first_trace)
        assert first.headers["X-Trace-Step"] == "1"

        second = client.get("/healthz", headers={"X-Trace-Id": "t-py-5", "X-Trace-Step": "2"})
        assert second.status_code == 200
        assert second.json() == {"status": "ok", "service": "mcp-intel"}
        assert second.headers["X-Trace-Id"] == "t-py-5"
        assert second.headers["X-Trace-Step"] == "2"

    logs = _access_logs(capsys.readouterr().out)
    assert len(logs) == 2
    for entry in logs:
        assert TIMESTAMP_PATTERN.match(entry["timestamp"])
        assert entry["service"] == "mcp-intel"
        assert "env" not in entry
    assert logs[0]["traceId"] == first_trace
    assert logs[0]["step"] == 1
    assert logs[1]["traceId"] == "t-py-5"
    assert logs[1]["step"] == 2


def test_p06_mcp_protocol_through_middleware(capsys: pytest.CaptureFixture[str]) -> None:
    """验证经中间件完成 initialize 与 tools/list，响应与访问日志保持预期。"""
    configure_logging("mcp-intel")
    headers = {
        "Content-Type": "application/json",
        "Accept": "application/json, text/event-stream",
        "X-Trace-Id": "t-py-6",
        "X-Trace-Step": "3",
    }
    initialize_body = {
        "jsonrpc": "2.0",
        "id": 1,
        "method": "initialize",
        "params": {
            "protocolVersion": "2025-11-25",
            "capabilities": {},
            "clientInfo": {"name": "wcow-test", "version": "0.1.0"},
        },
    }
    with _client() as client:
        response = client.post("/mcp", json=initialize_body, headers=headers)
        assert response.status_code == 200
        assert response.headers["X-Trace-Id"] == "t-py-6"
        session_id = response.headers.get("Mcp-Session-Id")
        assert session_id

        session_headers = {**headers, "Mcp-Session-Id": session_id}
        client.post(
            "/mcp",
            json={"jsonrpc": "2.0", "method": "notifications/initialized"},
            headers={**session_headers, "MCP-Protocol-Version": "2025-11-25"},
        )
        list_response = client.post(
            "/mcp",
            json={"jsonrpc": "2.0", "id": 2, "method": "tools/list", "params": {}},
            headers={**session_headers, "MCP-Protocol-Version": "2025-11-25"},
        )
        assert list_response.status_code == 200
        assert list_response.headers["X-Trace-Id"] == "t-py-6"
        text = list_response.text
        data_lines = [line[5:].strip() for line in text.splitlines() if line.startswith("data:")]
        payload = json.loads(data_lines[-1]) if data_lines else list_response.json()
        tools = payload["result"]["tools"]
        assert {tool["name"] for tool in tools} == {
            "summarize_code",
            "rerank",
            "static_scan",
        }

    logs = _access_logs(capsys.readouterr().out)
    assert logs
    assert any("status=200" in entry["message"] for entry in logs)
    for entry in logs:
        message = entry["message"]
        assert "method=POST" in message
        assert "path=/mcp" in message
        assert entry["traceId"] == "t-py-6"
        assert entry["step"] == 3


def test_p07_log_level_debug_emits_debug_and_reports_effective(
    monkeypatch: pytest.MonkeyPatch, capsys: pytest.CaptureFixture[str]
) -> None:
    """验证 WCOW_LOG_LEVEL=DEBUG 时输出 DEBUG 日志并在启动日志报告生效级别。"""
    monkeypatch.setenv("WCOW_LOG_LEVEL", "debug")
    configure_logging("mcp-intel")
    logging.getLogger("wcow_mcp_intel.test").debug("debug-visible")
    messages = [entry["message"] for entry in _parse_logs(capsys.readouterr().out)]
    assert any("日志级别已生效" in str(message) and "DEBUG" in str(message) for message in messages)
    assert "debug-visible" in messages


def test_p08_invalid_log_level_falls_back_to_info(
    monkeypatch: pytest.MonkeyPatch, capsys: pytest.CaptureFixture[str]
) -> None:
    """验证非法 WCOW_LOG_LEVEL 回退 INFO、过滤 DEBUG 并输出 WARN 提示。"""
    monkeypatch.setenv("WCOW_LOG_LEVEL", "verbose")
    configure_logging("mcp-intel")
    logging.getLogger("wcow_mcp_intel.test").debug("debug-hidden")
    logging.getLogger("wcow_mcp_intel.test").info("info-visible")
    logs = _parse_logs(capsys.readouterr().out)
    messages = [entry["message"] for entry in logs]
    assert "debug-hidden" not in messages
    assert "info-visible" in messages
    assert any(entry["level"] == "WARN" and "回退" in str(entry["message"]) for entry in logs)


def test_p09_default_log_level_is_info(
    monkeypatch: pytest.MonkeyPatch, capsys: pytest.CaptureFixture[str]
) -> None:
    """验证未设置 WCOW_LOG_LEVEL 时默认 INFO，过滤 DEBUG 并报告 INFO。"""
    monkeypatch.delenv("WCOW_LOG_LEVEL", raising=False)
    configure_logging("mcp-intel")
    logging.getLogger("wcow_mcp_intel.test").debug("debug-hidden")
    logging.getLogger("wcow_mcp_intel.test").info("info-visible")
    messages = [entry["message"] for entry in _parse_logs(capsys.readouterr().out)]
    assert "debug-hidden" not in messages
    assert "info-visible" in messages
    assert any("日志级别已生效" in str(message) and "INFO" in str(message) for message in messages)


def test_p10_resolve_log_level_rules() -> None:
    """验证级别解析的大小写不敏感、默认值与非法回退规则。"""
    assert resolve_log_level(None) == (logging.INFO, "INFO", False)
    assert resolve_log_level("  ") == (logging.INFO, "INFO", False)
    assert resolve_log_level("warn") == (logging.WARNING, "WARN", False)
    assert resolve_log_level("ERROR") == (logging.ERROR, "ERROR", False)
    assert resolve_log_level("debug") == (logging.DEBUG, "DEBUG", False)
    assert resolve_log_level("verbose") == (logging.INFO, "INFO", True)
