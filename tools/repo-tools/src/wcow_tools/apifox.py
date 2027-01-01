"""Apifox 接口同步模块。

通过 Apifox 开放 API 与项目接口 API 完成三类操作：
``sync_openapi`` 按本地 OpenAPI 契约与远端接口差异最小化创建或更新接口，并维护脚本库；
``add_endpoint`` 新增单个 HTTP 接口，并写入请求头、请求体与前后置脚本；
``check_sync`` 导出远端 OpenAPI 文档并与本地契约比对差异。
令牌与项目 ID 优先读取命令行参数，其次进程环境变量，最后读取
``infra/secrets/apifox.json``。
"""

from __future__ import annotations

import copy
import json
import os
import time
import urllib.error
import urllib.request
from collections import Counter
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
FORM_MEDIA_TYPE = "application/x-www-form-urlencoded"
MERGE_PATCH_MEDIA_TYPE = "application/merge-patch+json"

# 固定脚本库条目名称
SESSION_EXTRACT_LIBRARY = "wcow-token-extract"
TOKEN_REFRESH_LIBRARY = "wcow-token-refresh"
CONTENT_TYPE_FORM_LIBRARY = "wcow-content-type-form"
CONTENT_TYPE_MERGE_PATCH_LIBRARY = "wcow-content-type-merge-patch"
TOKEN_LIBRARY_NAMES = frozenset({SESSION_EXTRACT_LIBRARY, TOKEN_REFRESH_LIBRARY})
CONTENT_TYPE_LIBRARY_NAMES = frozenset(
    {CONTENT_TYPE_FORM_LIBRARY, CONTENT_TYPE_MERGE_PATCH_LIBRARY}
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
# 受保护接口后置脚本：401 未登录或 403 登录过期时使用 refreshToken 调用刷新接口并写回新令牌
TOKEN_REFRESH_SCRIPT = """function needRefresh() {
  return pm.response.code == 401 || pm.response.code == 403;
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


def _content_type_script(content_type: str) -> str:
    """构造在请求发送前强制覆盖 Content-Type 的前置脚本。

    Apifox 接口用例会保存独立的请求体类型，运行用例时可能仍发送 application/json，
    通过前置脚本在发送前覆盖请求头可保证所有运行方式都携带契约要求的媒体类型。

    参数：
        content_type: 契约声明的请求体媒体类型。
    返回：
        前置脚本内容。
    """
    return (
        "pm.request.headers.upsert({\n"
        '  key: "Content-Type",\n'
        f'  value: "{content_type}"\n'
        "});"
    )


CONTENT_TYPE_FORM_SCRIPT = _content_type_script(FORM_MEDIA_TYPE)
CONTENT_TYPE_MERGE_PATCH_SCRIPT = _content_type_script(MERGE_PATCH_MEDIA_TYPE)

# 脚本库固定四条脚本名称与内容映射
SCRIPT_LIBRARY_SCRIPTS: dict[str, str] = {
    SESSION_EXTRACT_LIBRARY: SESSION_EXTRACT_SCRIPT,
    TOKEN_REFRESH_LIBRARY: TOKEN_REFRESH_SCRIPT,
    CONTENT_TYPE_FORM_LIBRARY: CONTENT_TYPE_FORM_SCRIPT,
    CONTENT_TYPE_MERGE_PATCH_LIBRARY: CONTENT_TYPE_MERGE_PATCH_SCRIPT,
}


class ApifoxError(RuntimeError):
    """Apifox 配置或 API 调用错误。"""


@dataclass(frozen=True)
class ApifoxConfig:
    """Apifox 访问配置。"""

    token: str
    project_id: str
    base_url: str


@dataclass(frozen=True)
class ScriptNeed:
    """接口所需脚本的原始描述，尚未决定引用脚本库还是内联写入。

    属性：
        field: 处理器所属字段，``preProcessors`` 或 ``postProcessors``。
        timing: 执行时机，``prerequest`` 或 ``postresponse``。
        library_name: 对应脚本库条目名称，单接口自定义脚本为 ``None``。
        script: 脚本文本。
    """

    field: str
    timing: str
    library_name: str | None
    script: str


@dataclass(frozen=True)
class ScriptSpec:
    """接口所需脚本的最终处理器项。

    属性：
        field: 处理器所属字段，``preProcessors`` 或 ``postProcessors``。
        timing: 执行时机，``prerequest`` 或 ``postresponse``。
        processor: 写入接口的处理器项，内联脚本或脚本库引用。
    """

    field: str
    timing: str
    processor: dict[str, Any]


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
            "X-Project-Id": config.project_id,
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
    if not raw.strip():
        return {}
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


def _library_script_item(entry: dict[str, Any], timing: str) -> dict[str, Any]:
    """构造引用脚本库条目的处理器项，不写入内联脚本内容。

    参数：
        entry: 脚本库条目，需包含 ``id`` 与 ``name``。
        timing: 执行时机，``prerequest`` 或 ``postresponse``。
    返回：
        引用脚本库条目的处理器项。
    """
    return {
        "executionTiming": timing,
        "defaultEnable": True,
        "enable": True,
        "data": [entry.get("id")],
        "type": "commonScript",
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


def _list_script_library(config: ApifoxConfig) -> list[dict[str, Any]]:
    """获取项目脚本库条目列表。

    参数：
        config: Apifox 访问配置。
    返回：
        脚本库条目列表；远端未返回列表时返回空列表。
    """
    payload = _request(
        config,
        "GET",
        f"/api/v1/projects/{config.project_id}/api-case-scripts",
    )
    data = payload.get("data")
    if isinstance(data, list):
        return [item for item in data if isinstance(item, dict)]
    if isinstance(data, dict):
        items = data.get("list")
        if isinstance(items, list):
            return [item for item in items if isinstance(item, dict)]
    return []


def _script_library_content(entry: dict[str, Any]) -> str:
    """读取脚本库条目的脚本内容，兼容 ``script`` 与 ``content`` 字段。"""
    for key in ("script", "content"):
        value = entry.get(key)
        if isinstance(value, str):
            return value
    return ""


def _upsert_script_library_script(
    config: ApifoxConfig, name: str, script: str
) -> tuple[dict[str, Any], bool]:
    """按名称写入或更新脚本库条目，内容一致时跳过。

    参数：
        config: Apifox 访问配置。
        name: 脚本库条目名称。
        script: 脚本内容。
    返回：
        脚本库条目对象与是否发生创建或更新的标记。
    """
    base_path = "/api/v1/api-case-scripts"
    existing = next(
        (entry for entry in _list_script_library(config) if entry.get("name") == name),
        None,
    )
    if existing is None:
        payload = {"name": name, "description": "", "content": script}
        result = _request(config, "POST", base_path, payload)
        created = result.get("data")
        entry = created if isinstance(created, dict) else payload
        entry = dict(entry)
        entry.setdefault("name", name)
        entry.setdefault("content", script)
        return entry, True
    if _script_library_content(existing) == script and existing.get("enable", True):
        return existing, False
    entry_id = existing.get("id")
    if entry_id is None:
        raise ApifoxError(f"Apifox 脚本库条目缺少 id: {name}")
    payload = {
        "name": name,
        "description": existing.get("description") or "",
        "content": script,
    }
    result = _request(config, "PUT", f"{base_path}/{entry_id}", payload)
    updated = result.get("data")
    entry = updated if isinstance(updated, dict) else payload
    entry = dict(entry)
    entry.setdefault("id", entry_id)
    entry.setdefault("name", name)
    entry.setdefault("content", script)
    return entry, True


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
    content_type = "application/json"
    if body is not None:
        raw_body = _load_value(body, repo_root)
        try:
            parsed_body = json.loads(raw_body)
        except json.JSONDecodeError as error:
            raise ApifoxError(f"请求体不是合法 JSON: {error}") from error
        content_type = next(
            (
                str(item.get("example", ""))
                for item in header_items
                if item["name"].lower() == "content-type"
            ),
            "",
        ) or "application/json"
        request_body = {
            "type": "raw" if content_type != "application/json" else "application/json",
            "jsonSchema": _infer_schema(parsed_body),
            "parameters": [],
            "required": False,
            "additionalContentTypes": [],
            "oasExtensions": "",
            "example": json.dumps(parsed_body, ensure_ascii=False),
            "description": "",
        }
        if content_type != "application/json":
            request_body["mediaType"] = content_type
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
    elif body is not None and content_type != "application/json":
        payload["preProcessors"] = [
            _script_item(_content_type_script(content_type), "prerequest")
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


def _resolved_parameters(
    document: dict[str, Any], operation: dict[str, Any]
) -> list[dict[str, Any]]:
    """解析操作参数列表中的本地 ``$ref`` 引用。

    参数：
        document: 本地 OpenAPI 文档。
        operation: 操作定义对象。
    返回：
        解析后的参数对象列表。
    """
    parameters = operation.get("parameters")
    if not isinstance(parameters, list):
        return []
    components = document.get("components")
    definitions = components.get("parameters") if isinstance(components, dict) else None
    resolved: list[dict[str, Any]] = []
    for parameter in parameters:
        if not isinstance(parameter, dict):
            continue
        if "$ref" in parameter:
            ref = str(parameter["$ref"])
            key = ref.rsplit("/", 1)[-1]
            target = definitions.get(key) if isinstance(definitions, dict) else None
            if isinstance(target, dict):
                resolved.append(target)
            continue
        resolved.append(parameter)
    return resolved


def _operation_has_authorization_header(
    document: dict[str, Any], operation: dict[str, Any]
) -> bool:
    """判断本地操作是否声明了 Authorization 请求头参数。"""
    for parameter in _resolved_parameters(document, operation):
        if parameter.get("name") == "Authorization" and parameter.get("in") == "header":
            return True
    return False


def _parameter_example(parameter: dict[str, Any]) -> str:
    """提取本地参数示例值，优先显式 example 与 schema 默认值。"""
    example = parameter.get("example")
    if example is not None:
        return str(example)
    schema = parameter.get("schema")
    if isinstance(schema, dict):
        for key in ("default", "const"):
            if schema.get(key) is not None:
                return str(schema[key])
        enum = schema.get("enum")
        if isinstance(enum, list) and enum:
            return str(enum[0])
    return ""


def _parameters_payload(
    document: dict[str, Any], operation: dict[str, Any], content_type: str
) -> dict[str, list[dict[str, Any]]]:
    """将本地 OpenAPI 参数转换为 Apifox 接口参数分组结构。

    参数：
        document: 本地 OpenAPI 文档。
        operation: 操作定义对象。
        content_type: 请求体媒体类型，非 JSON 时补充显式 Content-Type 请求头。
    返回：
        按 path/query/header/cookie 分组的 Apifox 参数结构。
    """
    groups: dict[str, list[dict[str, Any]]] = {
        "path": [],
        "query": [],
        "header": [],
        "cookie": [],
    }
    for parameter in _resolved_parameters(document, operation):
        location = str(parameter.get("in") or "")
        if location not in groups:
            continue
        schema = parameter.get("schema")
        schema_type = schema.get("type") if isinstance(schema, dict) else None
        groups[location].append(
            {
                "name": str(parameter.get("name") or ""),
                "required": bool(parameter.get("required", False)),
                "enable": True,
                "description": str(parameter.get("description") or ""),
                "example": _parameter_example(parameter),
                "type": str(schema_type or "string"),
            }
        )
    if content_type and content_type != "application/json":
        header_item = _parse_header(f"Content-Type: {content_type}")
        headers = [
            header_item
            if str(header.get("name", "")).lower() == "content-type"
            else header
            for header in groups["header"]
        ]
        if not any(str(header.get("name", "")).lower() == "content-type" for header in headers):
            headers = [header_item, *headers]
        groups["header"] = headers
    return groups


def _request_body_payload(
    document: dict[str, Any], operation: dict[str, Any], content_type: str
) -> dict[str, Any] | None:
    """将本地 OpenAPI 请求体转换为 Apifox 接口请求体结构。

    参数：
        document: 本地 OpenAPI 文档。
        operation: 操作定义对象。
        content_type: 请求体媒体类型。
    返回：
        Apifox 请求体结构；无请求体时返回 ``None``。
    """
    if not content_type:
        return None
    request_body = operation.get("requestBody")
    if not isinstance(request_body, dict):
        return None
    content = request_body.get("content")
    media = content.get(content_type) if isinstance(content, dict) else None
    schema = media.get("schema") if isinstance(media, dict) else None
    json_schema: dict[str, Any] = {}
    if isinstance(schema, dict) and "$ref" not in schema:
        json_schema = copy.deepcopy(schema)
    body: dict[str, Any] = {
        "type": "raw" if content_type != "application/json" else "application/json",
        "jsonSchema": json_schema,
        "parameters": [],
        "required": bool(request_body.get("required", False)),
        "additionalContentTypes": [],
        "oasExtensions": "",
        "example": "",
        "description": "",
    }
    if content_type != "application/json":
        body["mediaType"] = content_type
    return body


def _script_needs(
    method: str,
    path: str,
    operation: dict[str, Any],
    content_type: str,
    document: dict[str, Any],
) -> list[ScriptNeed]:
    """计算单个本地操作所需的脚本清单。

    参数：
        method: 大写 HTTP 方法。
        path: 接口路径。
        operation: 本地操作定义对象。
        content_type: 请求体媒体类型。
        document: 本地 OpenAPI 文档。
    返回：
        所需脚本描述列表。
    """
    needs: list[ScriptNeed] = []
    if content_type and content_type != "application/json":
        if content_type == FORM_MEDIA_TYPE:
            needs.append(
                ScriptNeed(
                    "preProcessors",
                    "prerequest",
                    CONTENT_TYPE_FORM_LIBRARY,
                    CONTENT_TYPE_FORM_SCRIPT,
                )
            )
        elif content_type == MERGE_PATCH_MEDIA_TYPE:
            needs.append(
                ScriptNeed(
                    "preProcessors",
                    "prerequest",
                    CONTENT_TYPE_MERGE_PATCH_LIBRARY,
                    CONTENT_TYPE_MERGE_PATCH_SCRIPT,
                )
            )
        else:
            needs.append(
                ScriptNeed(
                    "preProcessors",
                    "prerequest",
                    None,
                    _content_type_script(content_type),
                )
            )
    if (method == "POST" and path == "/api/sessions") or (
        method == "PATCH" and path == "/api/sessions/current"
    ):
        needs.append(
            ScriptNeed(
                "postProcessors",
                "postresponse",
                SESSION_EXTRACT_LIBRARY,
                SESSION_EXTRACT_SCRIPT,
            )
        )
    elif _operation_has_authorization_header(document, operation):
        needs.append(
            ScriptNeed(
                "postProcessors",
                "postresponse",
                TOKEN_REFRESH_LIBRARY,
                TOKEN_REFRESH_SCRIPT,
            )
        )
    return needs


def _build_script_specs(
    needs: list[ScriptNeed], library_entries: dict[str, dict[str, Any]]
) -> list[ScriptSpec]:
    """按脚本库写入结果构造最终处理器项，多接口共享脚本引用脚本库，单接口保持内联。"""
    specs: list[ScriptSpec] = []
    for need in needs:
        if need.library_name and need.library_name in library_entries:
            processor = _library_script_item(library_entries[need.library_name], need.timing)
        else:
            processor = _script_item(need.script, need.timing)
        specs.append(ScriptSpec(need.field, need.timing, processor))
    return specs


def _is_managed_processor(processor: Any, field: str) -> bool:
    """判断远端处理器项是否由同步工具托管的目标脚本项。

    参数：
        processor: 远端处理器项。
        field: 处理器所属字段，``preProcessors`` 或 ``postProcessors``。
    返回：
        属于目标脚本项时返回 True。
    """
    if not isinstance(processor, dict):
        return False
    processor_type = str(processor.get("type") or "")
    if processor_type == "commonScript":
        return field in {"preProcessors", "postProcessors"}
    data = processor.get("data")
    if not isinstance(data, str):
        return False
    if field == "postProcessors":
        looks_like_refresh = "pm.sendRequest" in data and "/api/sessions/current" in data
        looks_like_extract = (
            "pm.response.code >= 200" in data
            and "accessToken" in data
            and "refreshToken" in data
            and "pm.sendRequest" not in data
        )
        return looks_like_refresh or looks_like_extract
    if field == "preProcessors":
        return "pm.request.headers.upsert" in data and '"Content-Type"' in data
    return False


def _processor_matches(existing: dict[str, Any], desired: dict[str, Any]) -> bool:
    """判断远端处理器项与期望处理器项语义一致。"""
    if existing == desired:
        return True
    if existing.get("type") != desired.get("type"):
        return False
    if desired.get("type") == "customScript":
        return (
            existing.get("data") == desired.get("data")
            and existing.get("executionTiming") == desired.get("executionTiming")
            and existing.get("enable", True) == desired.get("enable", True)
            and existing.get("defaultEnable", True) == desired.get("defaultEnable", True)
        )
    if desired.get("type") == "commonScript":
        return (
            existing.get("data") == desired.get("data")
            and existing.get("executionTiming") == desired.get("executionTiming")
            and existing.get("enable", True) == desired.get("enable", True)
            and existing.get("defaultEnable", True) == desired.get("defaultEnable", True)
        )
    return False


def _diff_processors(
    current: Any, desired_items: list[dict[str, Any]], field: str
) -> list[dict[str, Any]] | None:
    """计算处理器列表差异，仅新增、替换或移除目标脚本项。

    参数：
        current: 远端当前处理器列表。
        desired_items: 期望写入的目标处理器项列表。
        field: 处理器所属字段。
    返回：
        需要变更时返回新的处理器列表，无需变更时返回 ``None``。
    """
    current_list = current if isinstance(current, list) else []
    managed = [
        processor
        for processor in current_list
        if _is_managed_processor(processor, field)
    ]
    if len(managed) == len(desired_items) and all(
        _processor_matches(existing, desired)
        for existing, desired in zip(managed, desired_items)
    ):
        return None
    new_list: list[dict[str, Any]] = []
    inserted = False
    for processor in current_list:
        if _is_managed_processor(processor, field):
            if not inserted:
                new_list.extend(desired_items)
                inserted = True
            continue
        new_list.append(processor)
    if not inserted:
        new_list.extend(desired_items)
    if new_list == current_list:
        return None
    return new_list


def _diff_content_type_header(
    item: dict[str, Any], content_type: str
) -> dict[str, Any] | None:
    """计算参数差异，仅新增或替换 Content-Type 请求头一项。

    参数：
        item: 远端接口定义对象。
        content_type: 契约声明的请求体媒体类型。
    返回：
        需要变更时返回新的参数结构，无需变更时返回 ``None``。
    """
    if not content_type or content_type == "application/json":
        return None
    parameters = item.get("parameters")
    if not isinstance(parameters, dict):
        parameters = {"path": [], "query": [], "header": [], "cookie": []}
    headers = parameters.get("header")
    if not isinstance(headers, list):
        headers = []
    desired = _parse_header(f"Content-Type: {content_type}")
    existing_index = next(
        (
            index
            for index, header in enumerate(headers)
            if isinstance(header, dict)
            and str(header.get("name", "")).lower() == "content-type"
        ),
        None,
    )
    if existing_index is not None:
        existing = headers[existing_index]
        if (
            str(existing.get("example", "")) == content_type
            and existing.get("enable", True)
            and existing.get("required", True) == desired["required"]
        ):
            return None
        new_headers = [
            desired if index == existing_index else header
            for index, header in enumerate(headers)
        ]
    else:
        new_headers = [desired, *headers]
    new_parameters = dict(parameters)
    new_parameters["header"] = new_headers
    return new_parameters


def _diff_request_body(
    item: dict[str, Any], content_type: str
) -> dict[str, Any] | None:
    """计算请求体差异，仅同步 Body 类型与 mediaType。

    参数：
        item: 远端接口定义对象。
        content_type: 契约声明的请求体媒体类型。
    返回：
        需要变更时返回新的请求体结构，无需变更时返回 ``None``。
    """
    if not content_type or content_type == "application/json":
        return None
    request_body = item.get("requestBody")
    if not isinstance(request_body, dict):
        return None
    if request_body.get("type") == "raw" and request_body.get("mediaType") == content_type:
        return None
    updated = copy.deepcopy(request_body)
    updated["type"] = "raw"
    updated["mediaType"] = content_type
    return updated


def _diff_endpoint(
    item: dict[str, Any],
    operation: dict[str, Any],
    content_type: str,
    scripts: list[ScriptSpec],
) -> dict[str, Any]:
    """计算远端接口与本地契约的最小变更集合。

    仅计算 ``name``、``requestBody.type``/``mediaType``、``parameters.header`` 中的
    Content-Type 项以及目标前后置脚本差异；``description``、``responses``、其他请求头与
    参数不进入变更集合。

    参数：
        item: 远端接口定义对象。
        operation: 本地 OpenAPI 操作定义对象。
        content_type: 请求体媒体类型。
        scripts: 期望的脚本处理器项列表。
    返回：
        字段名到新值的变更字典，无变更时为空字典。
    """
    changes: dict[str, Any] = {}
    summary = operation.get("summary")
    desired_name = "" if summary is None else str(summary)
    if str(item.get("name") or "") != desired_name:
        changes["name"] = desired_name
    request_body = _diff_request_body(item, content_type)
    if request_body is not None:
        changes["requestBody"] = request_body
    parameters = _diff_content_type_header(item, content_type)
    if parameters is not None:
        changes["parameters"] = parameters
    for field in ("preProcessors", "postProcessors"):
        desired_items = [
            script.processor for script in scripts if script.field == field
        ]
        processors = _diff_processors(item.get(field), desired_items, field)
        if processors is not None:
            changes[field] = processors
    return changes


def _minimal_endpoint_payload(
    item: dict[str, Any], changes: dict[str, Any]
) -> dict[str, Any]:
    """基于远端接口深拷贝构造更新请求体，仅覆写发生变更的字段。

    参数：
        item: 远端接口定义对象。
        changes: ``_diff_endpoint`` 计算出的变更字典。
    返回：
        更新接口定义的请求体，与远端差异仅限变更字段。
    """
    payload = copy.deepcopy(item)
    for key, value in changes.items():
        payload[key] = copy.deepcopy(value)
    return payload


def _create_endpoint_payload(
    document: dict[str, Any],
    operation: dict[str, Any],
    method: str,
    path: str,
    content_type: str,
    scripts: list[ScriptSpec],
    folder_id: int,
) -> dict[str, Any]:
    """按本地单个操作构造新建接口的请求体。

    参数：
        document: 本地 OpenAPI 文档。
        operation: 本地操作定义对象。
        method: 大写 HTTP 方法。
        path: 接口路径。
        content_type: 请求体媒体类型。
        scripts: 期望的脚本处理器项列表。
        folder_id: Apifox 目录 id。
    返回：
        新建接口的请求体。
    """
    summary = operation.get("summary")
    payload: dict[str, Any] = {
        "name": "" if summary is None else str(summary),
        "method": method,
        "path": path,
        "folderId": folder_id,
        "description": str(operation.get("description") or ""),
        "tags": operation.get("tags") or [],
        "parameters": _parameters_payload(document, operation, content_type),
    }
    request_body = _request_body_payload(document, operation, content_type)
    if request_body is not None:
        payload["requestBody"] = request_body
    pre_processors = [
        script.processor for script in scripts if script.field == "preProcessors"
    ]
    post_processors = [
        script.processor for script in scripts if script.field == "postProcessors"
    ]
    if pre_processors:
        payload["preProcessors"] = pre_processors
    if post_processors:
        payload["postProcessors"] = post_processors
    return payload


def _extract_operations(
    document: dict[str, Any],
) -> dict[tuple[str, str], dict[str, Any]]:
    """从本地 OpenAPI 文档提取 ``(大写方法, 路径) -> 操作定义`` 映射。"""
    operations: dict[tuple[str, str], dict[str, Any]] = {}
    paths = document.get("paths")
    if not isinstance(paths, dict):
        return operations
    for path, item in paths.items():
        if not isinstance(item, dict):
            continue
        for method, operation in item.items():
            if str(method).lower() not in HTTP_METHODS or not isinstance(operation, dict):
                continue
            operations[(str(method).upper(), str(path))] = operation
    return operations


def sync_openapi(
    repo_root: Path,
    *,
    spec_path: str | None = None,
    token: str | None = None,
    project_id: str | None = None,
    base_url: str | None = None,
    secret_file: str | None = None,
) -> dict[str, Any]:
    """按本地 OpenAPI 契约与远端差异最小化同步 Apifox 项目。

    参数：
        repo_root: 仓库根目录。
        spec_path: OpenAPI 文件路径，默认 ``contracts/http/openapi.yaml``。
        token: 覆盖默认令牌。
        project_id: 覆盖默认项目 ID。
        base_url: 覆盖默认 API 地址。
        secret_file: 覆盖默认密钥文件。
    返回：
        同步结果数据，包含 ``counters`` 统计。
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
    document = _load_document(path)
    operations = _extract_operations(document)
    if not operations:
        raise ApifoxError(f"OpenAPI 文件 paths 为空: {path}")

    needs_by_endpoint: dict[tuple[str, str], tuple[str, list[ScriptNeed]]] = {}
    script_usage: Counter[str] = Counter()
    for key, operation in operations.items():
        method, endpoint_path = key
        content_type = _request_content_type(operation)
        needs = _script_needs(method, endpoint_path, operation, content_type, document)
        needs_by_endpoint[key] = (content_type, needs)
        for need in needs:
            if need.library_name:
                script_usage[need.library_name] += 1

    library_entries: dict[str, dict[str, Any]] = {}
    script_library_updated = 0
    for library_name, script in SCRIPT_LIBRARY_SCRIPTS.items():
        if script_usage.get(library_name, 0) >= 2:
            entry, changed = _upsert_script_library_script(config, library_name, script)
            library_entries[library_name] = entry
            if changed:
                script_library_updated += 1

    counters = {
        "endpointCreated": 0,
        "endpointUpdated": 0,
        "endpointSkipped": 0,
        "scriptLibraryUpdated": script_library_updated,
    }
    remote_by_key: dict[tuple[str, str], dict[str, Any]] = {}
    for item in _list_http_apis(config):
        item_method = str(item.get("method") or "").upper()
        item_path = str(item.get("path") or "")
        if item_method and item_path:
            remote_by_key[(item_method, item_path)] = item

    for key, operation in operations.items():
        method, endpoint_path = key
        content_type, needs = needs_by_endpoint[key]
        scripts = _build_script_specs(needs, library_entries)
        remote = remote_by_key.get(key)
        if remote is None:
            folder_id = _resolve_folder(config, operation.get("x-apifox-folder"))
            payload = _create_endpoint_payload(
                document, operation, method, endpoint_path, content_type, scripts, folder_id
            )
            _request(
                config,
                "POST",
                f"/api/v1/projects/{config.project_id}/http-apis",
                payload,
            )
            counters["endpointCreated"] += 1
            continue
        if remote.get("id") is None:
            counters["endpointSkipped"] += 1
            continue
        changes = _diff_endpoint(remote, operation, content_type, scripts)
        if not changes:
            counters["endpointSkipped"] += 1
            continue
        payload = _minimal_endpoint_payload(remote, changes)
        _request(
            config,
            "PUT",
            f"/api/v1/projects/{config.project_id}/http-apis/{remote['id']}",
            payload,
        )
        counters["endpointUpdated"] += 1
    return {"counters": counters}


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
