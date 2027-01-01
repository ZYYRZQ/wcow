"""Apifox 接口同步模块。

通过 Apifox 开放 API 与项目接口 API 完成两类操作：
``sync_openapi`` 将 OpenAPI 契约整体导入项目；
``add_endpoint`` 新增单个 HTTP 接口，并写入请求头、请求体与前后置脚本。
令牌与项目 ID 优先读取命令行参数，其次进程环境变量，最后读取
``infra/secrets/apifox.json``。
"""

from __future__ import annotations

import json
import os
import time
import urllib.error
import urllib.request
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import yaml

DEFAULT_BASE_URL = "https://api.apifox.com"
DEFAULT_SECRET_FILE = "infra/secrets/apifox.json"
DEFAULT_OPENAPI_FILE = "contracts/http/openapi.yaml"
API_VERSION = "2024-03-28"
REQUEST_TIMEOUT = 30
EXPORT_ATTEMPTS = 3
EXPORT_RETRY_INTERVAL = 2
HTTP_METHODS = frozenset({"get", "put", "post", "delete", "options", "head", "patch", "trace"})
IGNORE_ENDPOINTS: frozenset[tuple[str, str]] = frozenset(
    {
        ("POST", "/api/mcp/mcp-code"),
        ("POST", "/api/mcp/mcp-intel"),
        ("POST", "/api/mcp/mcp-sandbox"),
    }
)
# 登录与刷新接口后置脚本：2xx 响应时把令牌写入 Apifox 环境变量
SESSION_EXTRACT_SCRIPT = """if (pm.response.code >= 200 && pm.response.code < 300) {
  const json = pm.response.json();
  if (json.accessToken && json.refreshToken) {
    pm.environment.set("accessToken", json.accessToken);
    pm.environment.set("refreshToken", json.refreshToken);
    console.log("set accessToken: " + json.accessToken);
  }
}"""
# 受保护接口后置脚本：令牌失效时使用 refreshToken 调用刷新接口并写回新令牌
TOKEN_REFRESH_SCRIPT = """function needRefresh() {
  if (pm.response.code == 401) {
    return true;
  }
  if (pm.response.code == 403) {
    try {
      const body = pm.response.json();
      return !!(body && body.code == "UNAUTHENTICATED");
    } catch (e) {
      return false;
    }
  }
  return false;
}
if (needRefresh()) {
  const refreshToken = pm.environment.get("refreshToken");
  if (!refreshToken) {
    console.log("缺少 refreshToken，无法自动刷新");
  } else {
    const baseUrl = pm.environment.get("baseUrl") || "http://localhost:8080";
    pm.sendRequest({
      url: baseUrl + "/api/sessions/current",
      method: "PATCH",
      header: {
        "Content-Type": "application/merge-patch+json"
      },
      body: {
        mode: "raw",
        raw: JSON.stringify({ refreshToken: refreshToken })
      }
    }, function (err, res) {
      if (err) {
        console.log("刷新令牌请求异常: " + err.message);
        return;
      }
      if (res.code != 200) {
        console.log("刷新令牌失败 code=" + res.code + " body=" + res.text());
        return;
      }
      const data = res.json();
      pm.environment.set("accessToken", data.accessToken);
      pm.environment.set("refreshToken", data.refreshToken);
      console.log("令牌已刷新，请重新发送当前请求");
    });
  }
}"""


class ApifoxError(RuntimeError):
    """Apifox 配置或 API 调用错误。"""


@dataclass(frozen=True)
class ApifoxConfig:
    """Apifox 访问配置。"""

    token: str
    project_id: str
    base_url: str


def _read_json_file(path: Path) -> dict[str, Any]:
    """读取 JSON 对象文件，不存在时返回空字典。"""
    if not path.exists():
        return {}
    try:
        parsed = json.loads(path.read_text(encoding="utf-8"))
    except json.JSONDecodeError as error:
        raise ApifoxError(f"配置文件不是合法 JSON: {path} -> {error}") from error
    return parsed if isinstance(parsed, dict) else {}


def load_config(
    repo_root: Path,
    *,
    token: str | None = None,
    project_id: str | None = None,
    base_url: str | None = None,
    secret_file: str | None = None,
) -> ApifoxConfig:
    """加载并校验 Apifox 配置。

    参数：
        repo_root: 仓库根目录。
        token: 命令行传入的访问令牌。
        project_id: 命令行传入的项目 ID。
        base_url: 命令行传入的 API 基础地址。
        secret_file: 密钥文件路径，默认 ``infra/secrets/apifox.json``。
    返回：
        校验完成的 Apifox 配置。
    异常：
        ApifoxError: 缺少令牌或项目 ID 时抛出。
    """
    secret_path = Path(secret_file) if secret_file else repo_root / DEFAULT_SECRET_FILE
    if not secret_path.is_absolute():
        secret_path = repo_root / secret_path
    file_values = _read_json_file(secret_path)
    resolved_token = (
        token
        or os.environ.get("APIFOX_ACCESS_TOKEN")
        or str(file_values.get("token", ""))
    ).strip()
    resolved_project = (
        project_id
        or os.environ.get("APIFOX_PROJECT_ID")
        or str(file_values.get("projectId", ""))
    ).strip()
    resolved_base = (
        base_url
        or os.environ.get("APIFOX_BASE_URL")
        or str(file_values.get("baseUrl", ""))
        or DEFAULT_BASE_URL
    ).strip()
    if not resolved_token:
        raise ApifoxError("缺少 Apifox 访问令牌，请配置 APIFOX_ACCESS_TOKEN 或密钥文件")
    if not resolved_project:
        raise ApifoxError("缺少 Apifox 项目 ID，请配置 APIFOX_PROJECT_ID 或密钥文件")
    return ApifoxConfig(
        token=resolved_token,
        project_id=resolved_project,
        base_url=resolved_base.rstrip("/"),
    )


def _request(
    config: ApifoxConfig,
    method: str,
    path: str,
    body: dict[str, Any] | None = None,
) -> dict[str, Any]:
    """发送 Apifox API 请求并解析 JSON 响应。"""
    data = json.dumps(body, ensure_ascii=False).encode("utf-8") if body is not None else None
    request = urllib.request.Request(
        config.base_url + path,
        data=data,
        method=method,
        headers={
            "Authorization": f"Bearer {config.token}",
            "X-Apifox-Api-Version": API_VERSION,
            "Content-Type": "application/json",
            "Accept": "application/json",
            "User-Agent": "wcow-tools",
        },
    )
    try:
        with urllib.request.urlopen(request, timeout=REQUEST_TIMEOUT) as response:
            raw = response.read().decode("utf-8")
    except urllib.error.HTTPError as error:
        detail = error.read().decode("utf-8", errors="replace")[:300]
        raise ApifoxError(f"Apifox API 请求失败 {error.code}: {path} -> {detail}") from error
    except (urllib.error.URLError, TimeoutError, OSError) as error:
        raise ApifoxError(f"Apifox API 网络错误: {path} -> {error}") from error
    try:
        parsed = json.loads(raw)
    except json.JSONDecodeError as error:
        raise ApifoxError(f"Apifox API 返回非 JSON: {path} -> {raw[:200]}") from error
    if not isinstance(parsed, dict):
        raise ApifoxError(f"Apifox API 返回结构异常: {path}")
    if parsed.get("success") is False:
        raise ApifoxError(f"Apifox API 返回失败: {path} -> {raw[:300]}")
    return parsed


def _load_value(value: str, repo_root: Path) -> str:
    """读取参数值，支持 ``@文件`` 形式从文件加载内容。"""
    if not value.startswith("@"):
        return value
    path = Path(value[1:])
    if not path.is_absolute():
        path = repo_root / path
    if not path.is_file():
        raise ApifoxError(f"文件不存在: {path}")
    return path.read_text(encoding="utf-8")


def _parse_header(raw: str) -> dict[str, Any]:
    """把 ``Key: Value`` 文本解析为 Apifox 请求头参数结构。"""
    if ":" not in raw:
        raise ApifoxError(f"请求头格式应为 Key: Value: {raw}")
    key, value = raw.split(":", 1)
    return {
        "name": key.strip(),
        "required": True,
        "enable": True,
        "description": "",
        "example": value.strip(),
        "type": "string",
    }


def _infer_schema(value: Any) -> dict[str, Any]:
    """根据 JSON 示例值推断简单 JSON Schema。"""
    if isinstance(value, bool):
        return {"type": "boolean"}
    if isinstance(value, int):
        return {"type": "integer"}
    if isinstance(value, float):
        return {"type": "number"}
    if isinstance(value, str):
        return {"type": "string"}
    if isinstance(value, list):
        if value:
            return {"type": "array", "items": _infer_schema(value[0])}
        return {"type": "array"}
    if isinstance(value, dict):
        return {
            "type": "object",
            "properties": {str(key): _infer_schema(item) for key, item in value.items()},
        }
    return {}


def _script_item(script: str, timing: str) -> dict[str, Any]:
    """构造 Apifox 自定义脚本项。"""
    return {
        "executionTiming": timing,
        "defaultEnable": True,
        "enable": True,
        "data": script,
        "type": "customScript",
    }


def _list_folders(config: ApifoxConfig) -> list[dict[str, Any]]:
    """获取项目接口目录列表。"""
    payload = _request(
        config,
        "GET",
        f"/api/v1/projects/{config.project_id}/api-detail-folders",
    )
    folders = payload.get("data")
    return folders if isinstance(folders, list) else []


def _resolve_folder(config: ApifoxConfig, folder_path: str | None) -> int:
    """按 ``父目录/子目录`` 路径查找目录，不存在时自动创建。"""
    if not folder_path:
        return 0
    folders = _list_folders(config)
    parent_id = 0
    for name in [segment.strip() for segment in folder_path.split("/") if segment.strip()]:
        matched = next(
            (
                item
                for item in folders
                if item.get("name") == name and int(item.get("parentId") or 0) == parent_id
            ),
            None,
        )
        if matched is not None:
            parent_id = int(matched["id"])
            continue
        payload = _request(
            config,
            "POST",
            f"/api/v1/projects/{config.project_id}/api-folders",
            {"name": name, "parentId": parent_id},
        )
        created = payload.get("data")
        if not isinstance(created, dict) or "id" not in created:
            raise ApifoxError(f"创建 Apifox 目录失败: {folder_path}")
        parent_id = int(created["id"])
        folders = _list_folders(config)
    return parent_id


def add_endpoint(
    repo_root: Path,
    *,
    name: str,
    method: str,
    path: str,
    folder: str | None = None,
    headers: list[str] | None = None,
    body: str | None = None,
    pre_script: str | None = None,
    post_script: str | None = None,
    description: str = "",
    status: str = "developing",
    tags: list[str] | None = None,
    token: str | None = None,
    project_id: str | None = None,
    base_url: str | None = None,
    secret_file: str | None = None,
) -> dict[str, Any]:
    """新增单个接口到 Apifox 项目。

    参数：
        repo_root: 仓库根目录。
        name: 接口名称。
        method: HTTP 方法。
        path: 接口路径，以 ``/`` 开头。
        folder: 目标目录路径，支持多级 ``a/b``，不存在时自动创建。
        headers: ``Key: Value`` 形式的请求头列表。
        body: JSON 请求体字符串或 ``@文件``。
        pre_script: 前置脚本内容或 ``@文件``。
        post_script: 后置脚本内容或 ``@文件``。
        description: 接口描述。
        status: 接口状态，默认 ``developing``。
        tags: 标签列表。
        token: 覆盖默认令牌。
        project_id: 覆盖默认项目 ID。
        base_url: 覆盖默认 API 地址。
        secret_file: 覆盖默认密钥文件。
    返回：
        创建成功后的接口数据。
    """
    if not path.startswith("/"):
        raise ApifoxError(f"接口路径必须以 / 开头: {path}")
    config = load_config(
        repo_root,
        token=token,
        project_id=project_id,
        base_url=base_url,
        secret_file=secret_file,
    )
    folder_id = _resolve_folder(config, folder)
    header_items = [_parse_header(item) for item in (headers or [])]
    request_body: dict[str, Any] | None = None
    if body is not None:
        raw_body = _load_value(body, repo_root)
        try:
            parsed_body = json.loads(raw_body)
        except json.JSONDecodeError as error:
            raise ApifoxError(f"请求体不是合法 JSON: {error}") from error
        request_body = {
            "type": "application/json",
            "jsonSchema": _infer_schema(parsed_body),
            "parameters": [],
            "required": False,
            "additionalContentTypes": [],
            "oasExtensions": "",
            "example": json.dumps(parsed_body, ensure_ascii=False),
            "description": "",
        }
        if not any(item["name"].lower() == "content-type" for item in header_items):
            header_items.insert(0, _parse_header("Content-Type: application/json"))
    payload: dict[str, Any] = {
        "name": name,
        "method": method.upper(),
        "path": path,
        "folderId": folder_id,
        "status": status,
        "description": description,
        "tags": tags or [],
        "parameters": {"path": [], "query": [], "header": header_items, "cookie": []},
        "responses": [],
    }
    if request_body is not None:
        payload["requestBody"] = request_body
    if pre_script:
        payload["preProcessors"] = [
            _script_item(_load_value(pre_script, repo_root), "prerequest")
        ]
    if post_script:
        payload["postProcessors"] = [
            _script_item(_load_value(post_script, repo_root), "postresponse")
        ]
    result = _request(
        config,
        "POST",
        f"/api/v1/projects/{config.project_id}/http-apis",
        payload,
    )
    created = result.get("data")
    if not isinstance(created, dict):
        raise ApifoxError("Apifox 创建接口返回结构异常")
    return created


def _list_http_apis(config: ApifoxConfig) -> list[dict[str, Any]]:
    """分页获取 Apifox 项目全部 HTTP 接口定义。

    参数：
        config: Apifox 访问配置。
    返回：
        HTTP 接口定义对象列表；接口不可用时返回空列表。
    """
    items: list[dict[str, Any]] = []
    page = 1
    while page <= 100:
        payload = _request(
            config,
            "GET",
            f"/api/v1/projects/{config.project_id}/http-apis?page={page}&pageSize=100",
        )
        data = payload.get("data")
        if not isinstance(data, list) or not data:
            break
        items.extend(item for item in data if isinstance(item, dict))
        page += 1
    return items


def _endpoint_payload(item: dict[str, Any], script: str | None) -> dict[str, Any]:
    """构造更新接口定义的请求体，并按需写入指定后置脚本。

    参数：
        item: Apifox 远端接口定义对象。
        script: 后置脚本内容；为 ``None`` 时保留远端原有后置脚本。
    返回：
        更新接口定义的请求体。
    """
    payload: dict[str, Any] = {
        "name": item.get("name"),
        "method": item.get("method"),
        "path": item.get("path"),
        "folderId": item.get("folderId"),
        "status": item.get("status"),
        "description": item.get("description") or "",
        "tags": item.get("tags") or [],
        "parameters": item.get("parameters")
        or {"path": [], "query": [], "header": [], "cookie": []},
        "responses": item.get("responses") or [],
        "preProcessors": item.get("preProcessors") or [],
        "postProcessors": (
            [_script_item(script, "postresponse")]
            if script is not None
            else item.get("postProcessors") or []
        ),
    }
    if item.get("requestBody"):
        payload["requestBody"] = item["requestBody"]
    return payload


def _with_content_type_header(
    item: dict[str, Any], content_type: str
) -> tuple[dict[str, Any], bool]:
    """为非 JSON 请求体补充显式 Content-Type 请求头并同步媒体类型。

    Apifox 发送请求时按 Body 类型自动生成 Content-Type，非 application/json 的媒体类型
    必须通过显式请求头覆盖，否则会被发送为 application/json 导致服务端返回 415。

    参数：
        item: Apifox 远端接口定义对象。
        content_type: 契约声明的请求体媒体类型。
    返回：
        处理后的接口定义对象与是否发生变更的标记。
    """
    if not content_type or content_type == "application/json":
        return item, False
    updated = dict(item)
    changed = False
    parameters = updated.get("parameters")
    if not isinstance(parameters, dict):
        parameters = {"path": [], "query": [], "header": [], "cookie": []}
    headers = parameters.get("header")
    if not isinstance(headers, list):
        headers = []
    existing = next(
        (
            header
            for header in headers
            if isinstance(header, dict) and str(header.get("name", "")).lower() == "content-type"
        ),
        None,
    )
    if (
        existing is None
        or str(existing.get("example", "")) != content_type
        or not existing.get("enable", True)
    ):
        header_item = _parse_header(f"Content-Type: {content_type}")
        if existing is not None:
            headers = [header_item if header is existing else header for header in headers]
        else:
            headers = [header_item, *headers]
        new_parameters = dict(parameters)
        new_parameters["header"] = headers
        updated["parameters"] = new_parameters
        changed = True
    request_body = updated.get("requestBody")
    if isinstance(request_body, dict) and request_body.get("mediaType") != content_type:
        new_body = dict(request_body)
        new_body["mediaType"] = content_type
        updated["requestBody"] = new_body
        changed = True
    return updated, changed


def configure_endpoint_scripts(
    config: ApifoxConfig,
    content_types: dict[tuple[str, str], str] | None = None,
) -> int:
    """为登录/刷新接口写入令牌提取脚本，为受保护接口写入自动刷新脚本。

    同时按契约声明的请求体媒体类型为接口补充显式 Content-Type 请求头。

    参数：
        config: Apifox 访问配置。
        content_types: ``(method, path) -> 请求体媒体类型`` 映射。
    返回：
        成功更新的接口数量。
    """
    configured = 0
    for item in _list_http_apis(config):
        method = str(item.get("method", "")).lower()
        path = str(item.get("path", ""))
        script: str | None = None
        if (method == "post" and path == "/api/sessions") or (
            method == "patch" and path == "/api/sessions/current"
        ):
            script = SESSION_EXTRACT_SCRIPT
        else:
            parameters = item.get("parameters")
            headers = parameters.get("header") if isinstance(parameters, dict) else None
            if isinstance(headers, list) and any(
                isinstance(header, dict) and header.get("name") == "Authorization"
                for header in headers
            ):
                script = TOKEN_REFRESH_SCRIPT
        content_type = (content_types or {}).get((method.upper(), path), "")
        updated_item, header_changed = _with_content_type_header(item, content_type)
        if script is None and not header_changed:
            continue
        if item.get("id") is None:
            continue
        _request(
            config,
            "PUT",
            f"/api/v1/projects/{config.project_id}/http-apis/{item['id']}",
            _endpoint_payload(updated_item, script),
        )
        configured += 1
    return configured


def sync_openapi(
    repo_root: Path,
    *,
    spec_path: str | None = None,
    token: str | None = None,
    project_id: str | None = None,
    base_url: str | None = None,
    secret_file: str | None = None,
) -> dict[str, Any]:
    """将 OpenAPI 契约整体导入 Apifox 项目。

    参数：
        repo_root: 仓库根目录。
        spec_path: OpenAPI 文件路径，默认 ``contracts/http/openapi.yaml``。
        token: 覆盖默认令牌。
        project_id: 覆盖默认项目 ID。
        base_url: 覆盖默认 API 地址。
        secret_file: 覆盖默认密钥文件。
    返回：
        导入结果数据，包含 counters 统计。
    """
    config = load_config(
        repo_root,
        token=token,
        project_id=project_id,
        base_url=base_url,
        secret_file=secret_file,
    )
    path = Path(spec_path) if spec_path else repo_root / DEFAULT_OPENAPI_FILE
    if not path.is_absolute():
        path = repo_root / path
    if not path.is_file():
        raise ApifoxError(f"OpenAPI 文件不存在: {path}")
    result = _request(
        config,
        "POST",
        f"/v1/projects/{config.project_id}/import-openapi?locale=zh-CN",
        {
            "input": path.read_text(encoding="utf-8"),
            "options": {
                "endpointOverwriteBehavior": "OVERWRITE_EXISTING",
                "schemaOverwriteBehavior": "OVERWRITE_EXISTING",
                "updateFolderOfChangedEndpoint": True,
            },
        },
    )
    data = result.get("data")
    imported = data if isinstance(data, dict) else {}
    content_types = _load_local_content_types(path)
    imported["postScriptsConfigured"] = configure_endpoint_scripts(config, content_types)
    return imported


@dataclass(frozen=True)
class SyncDiff:
    """本地契约与 Apifox 远端接口的差异。

    属性：
        missing: 本地存在、远端缺失的 ``(method, path)`` 列表。
        extra: 远端存在、本地缺失且不在忽略清单的 ``(method, path)`` 列表。
        changed: 两边都存在但 summary 不一致的 ``(method, path)`` 列表。
    """

    missing: list[tuple[str, str]]
    extra: list[tuple[str, str]]
    changed: list[tuple[str, str]]


def export_openapi(config: ApifoxConfig) -> dict[str, Any]:
    """导出 Apifox 项目当前的 OpenAPI 文档。

    参数：
        config: Apifox 访问配置。
    返回：
        导出的 OpenAPI 文档字典。
    异常：
        ApifoxError: 连续 3 次响应为空或非 JSON，或 API 调用失败时抛出。
    """
    last_error: Exception | None = None
    for attempt in range(EXPORT_ATTEMPTS):
        try:
            payload = _request(
                config,
                "POST",
                f"/v1/projects/{config.project_id}/export-openapi?locale=zh-CN",
                {
                    "scope": {"type": "ALL"},
                    "options": {"oasVersion": "3.1", "exportFormat": "JSON"},
                },
            )
        except ApifoxError as error:
            # 仅响应体非 JSON 时重试，4xx/5xx 与网络错误直接抛出
            if "返回非 JSON" not in str(error):
                raise
            last_error = error
        else:
            data = payload.get("data")
            if isinstance(data, str):
                try:
                    data = json.loads(data)
                except json.JSONDecodeError:
                    data = None
            if (not isinstance(data, dict) or not data) and (
                "openapi" in payload or "paths" in payload
            ):
                # 导出接口直接返回 OpenAPI 文档体时，顶层即为文档本身
                data = payload
            if isinstance(data, dict) and data:
                return data
            last_error = ApifoxError("Apifox 导出 OpenAPI 响应为空")
        if attempt < EXPORT_ATTEMPTS - 1:
            time.sleep(EXPORT_RETRY_INTERVAL)
    raise ApifoxError("Apifox 导出 OpenAPI 连续 3 次失败") from last_error


def _load_document(path: Path) -> dict[str, Any]:
    """读取并校验本地 OpenAPI 文件。

    参数：
        path: OpenAPI 文件路径。
    返回：
        OpenAPI 文档字典。
    异常：
        ApifoxError: 文件不存在、YAML 非法或结构异常时抛出。
    """
    if not path.is_file():
        raise ApifoxError(f"OpenAPI 文件不存在: {path}")
    try:
        document = yaml.safe_load(path.read_text(encoding="utf-8"))
    except yaml.YAMLError as error:
        raise ApifoxError(f"OpenAPI 文件不是合法 YAML: {path} -> {error}") from error
    if not isinstance(document, dict):
        raise ApifoxError(f"OpenAPI 文件结构异常: {path}")
    return document


def _load_local_endpoints(path: Path) -> dict[tuple[str, str], tuple[str, str, str]]:
    """读取本地 OpenAPI 文件并提取 ``(method, path) -> 接口签名`` 映射。

    参数：
        path: OpenAPI 文件路径。
    返回：
        接口签名映射字典。
    异常：
        ApifoxError: 文件不存在、YAML 非法或 paths 为空时抛出。
    """
    endpoints = _extract_endpoints(_load_document(path))
    if not endpoints:
        raise ApifoxError(f"OpenAPI 文件 paths 为空: {path}")
    return endpoints


def _load_local_content_types(path: Path) -> dict[tuple[str, str], str]:
    """读取本地 OpenAPI 文件并提取 ``(method, path) -> 请求体媒体类型`` 映射。

    参数：
        path: OpenAPI 文件路径。
    返回：
        请求体媒体类型映射；无请求体的接口值为空串。
    """
    document = _load_document(path)
    content_types: dict[tuple[str, str], str] = {}
    paths = document.get("paths")
    if not isinstance(paths, dict):
        return content_types
    for path_key, item in paths.items():
        if not isinstance(item, dict):
            continue
        for method, operation in item.items():
            if str(method).lower() not in HTTP_METHODS or not isinstance(operation, dict):
                continue
            content_types[(str(method).upper(), str(path_key))] = _request_content_type(operation)
    return content_types


def _request_content_type(operation: dict[str, Any]) -> str:
    """提取操作请求体的媒体类型，无请求体时返回空串。"""
    request_body = operation.get("requestBody")
    if not isinstance(request_body, dict):
        return ""
    content = request_body.get("content")
    if not isinstance(content, dict) or not content:
        return ""
    return sorted(str(key) for key in content)[0]


def _explicit_content_type(operation: dict[str, Any]) -> str:
    """提取操作显式声明的 Content-Type 请求头示例值，未声明时返回空串。"""
    parameters = operation.get("parameters")
    if not isinstance(parameters, list):
        return ""
    for parameter in parameters:
        if not isinstance(parameter, dict):
            continue
        if str(parameter.get("in", "")).lower() != "header":
            continue
        if str(parameter.get("name", "")).lower() != "content-type":
            continue
        example = parameter.get("example")
        if example:
            return str(example)
        schema = parameter.get("schema")
        if isinstance(schema, dict):
            for key in ("default", "const"):
                if schema.get(key):
                    return str(schema[key])
            enum = schema.get("enum")
            if isinstance(enum, list) and enum:
                return str(enum[0])
        return ""
    return ""


def _endpoint_signature(operation: dict[str, Any]) -> tuple[str, str, str]:
    """提取接口签名，用于对比契约与远端的名称、请求体媒体类型与显式 Content-Type。"""
    summary = operation.get("summary") or ""
    content_type = _request_content_type(operation)
    explicit = _explicit_content_type(operation)
    if not explicit and content_type and content_type != "application/json":
        explicit = content_type
    return (
        summary if isinstance(summary, str) else str(summary),
        content_type,
        explicit,
    )


def _extract_endpoints(document: dict[str, Any]) -> dict[tuple[str, str], tuple[str, str, str]]:
    """从 OpenAPI 文档中提取 ``(method, path) -> 接口签名`` 映射。"""
    endpoints: dict[tuple[str, str], tuple[str, str, str]] = {}
    paths = document.get("paths")
    if not isinstance(paths, dict):
        return endpoints
    for path, item in paths.items():
        if not isinstance(item, dict):
            continue
        for method, operation in item.items():
            if str(method).lower() not in HTTP_METHODS or not isinstance(operation, dict):
                continue
            endpoints[(str(method).upper(), str(path))] = _endpoint_signature(operation)
    return endpoints


def check_sync(
    repo_root: Path,
    *,
    spec_path: str | None = None,
    token: str | None = None,
    project_id: str | None = None,
    base_url: str | None = None,
    secret_file: str | None = None,
) -> SyncDiff:
    """对比本地 OpenAPI 契约与 Apifox 远端接口。

    参数：
        repo_root: 仓库根目录。
        spec_path: OpenAPI 文件路径，默认 ``contracts/http/openapi.yaml``。
        token: 覆盖默认令牌。
        project_id: 覆盖默认项目 ID。
        base_url: 覆盖默认 API 地址。
        secret_file: 覆盖默认密钥文件。
    返回：
        包含 missing、extra、changed 的差异对象。
    """
    config = load_config(
        repo_root,
        token=token,
        project_id=project_id,
        base_url=base_url,
        secret_file=secret_file,
    )
    path = Path(spec_path) if spec_path else repo_root / DEFAULT_OPENAPI_FILE
    if not path.is_absolute():
        path = repo_root / path
    local = _load_local_endpoints(path)
    remote = _extract_endpoints(export_openapi(config))
    def sort_key(item: tuple[str, str]) -> tuple[str, str]:
        return (item[1], item[0])

    missing = sorted((key for key in local if key not in remote), key=sort_key)
    extra = sorted(
        (key for key in remote if key not in local and key not in IGNORE_ENDPOINTS),
        key=sort_key,
    )
    changed = sorted(
        (key for key in local if key in remote and local[key] != remote[key]),
        key=sort_key,
    )
    return SyncDiff(missing=missing, extra=extra, changed=changed)
