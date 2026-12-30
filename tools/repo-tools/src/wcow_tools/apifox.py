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
import urllib.error
import urllib.request
from dataclasses import dataclass
from pathlib import Path
from typing import Any

DEFAULT_BASE_URL = "https://api.apifox.com"
DEFAULT_SECRET_FILE = "infra/secrets/apifox.json"
DEFAULT_OPENAPI_FILE = "contracts/http/openapi.yaml"
API_VERSION = "2024-03-28"
REQUEST_TIMEOUT = 30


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
    return data if isinstance(data, dict) else {}
