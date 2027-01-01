"""契约校验模块。

负责读取 ``contracts`` 目录下的 MCP 工具契约、错误示例、事件示例、
日志示例、AsyncAPI 与 OpenAPI 文档，并按仓库规范进行结构与语义校验。
校验失败时返回错误消息列表，由 CLI 汇总输出。
"""

from __future__ import annotations

import json
import re
from pathlib import Path
from typing import Any

import yaml  # type: ignore[import-untyped]
from jsonschema import Draft202012Validator  # type: ignore[import-untyped]

# 六类标准事件类型，顺序与契约文档保持一致
EVENT_TYPES = (
    "task.started",
    "agent.lifecycle",
    "tool.called",
    "tool.returned",
    "human.waiting",
    "task.finished",
)

# 事件类型到 payload schema 文件名的映射
PAYLOAD_SCHEMAS = {
    "task.started": "task-started.schema.json",
    "agent.lifecycle": "agent-lifecycle.schema.json",
    "tool.called": "tool-called.schema.json",
    "tool.returned": "tool-returned.schema.json",
    "human.waiting": "human-waiting.schema.json",
    "task.finished": "task-finished.schema.json",
}

# 允许在工具契约中声明的服务名
SERVICES = ("mcp-code", "mcp-intel", "mcp-sandbox", "gateway")

# 统一日志契约允许的 service 枚举值
LOG_SERVICES = (
    "platform-app",
    "orchestrator",
    "mcp-code",
    "mcp-intel",
    "mcp-sandbox",
    "web",
)

# 统一日志契约允许的 level 枚举值
LOG_LEVELS = ("DEBUG", "INFO", "WARN", "ERROR")

# 日志对象的标准字段集合，其余键视为服务附加业务字段
LOG_STANDARD_FIELDS = {
    "timestamp",
    "level",
    "service",
    "traceId",
    "step",
    "logger",
    "message",
    "error",
}

# 错误码到 (HTTP 状态码, 是否可重试) 的映射
ERROR_CODES: dict[str, tuple[int, bool]] = {
    "INVALID_ARGUMENT": (400, False),
    "UNAUTHENTICATED": (401, False),
    "LOGIN_EXPIRED": (403, False),
    "NOT_FOUND": (404, False),
    "CONFLICT": (409, False),
    "METHOD_NOT_ALLOWED": (405, False),
    "UNSUPPORTED_MEDIA_TYPE": (415, False),
    "IDEMPOTENCY_CONFLICT": (422, False),
    "RATE_LIMITED": (429, True),
    "INTERNAL": (500, False),
    "NOT_IMPLEMENTED": (501, False),
    "UPSTREAM_ERROR": (502, True),
    "CIRCUIT_OPEN": (503, True),
    "TIMEOUT": (504, True),
    "PATH_OUT_OF_ROOT": (400, False),
    "SANDBOX_TIMEOUT": (400, False),
    "SANDBOX_RESOURCE_EXCEEDED": (400, False),
    "SANDBOX_NETWORK_DENIED": (400, False),
    "SANDBOX_ISOLATION_VIOLATION": (400, False),
}

# OpenAPI 路径项中允许的 HTTP 方法（小写）
HTTP_METHODS = ("get", "post", "put", "patch", "delete", "head", "options")

# RESTful 路径中禁止出现的动词段（动作应由 HTTP 方法表达）
VERB_SEGMENTS = {
    "abort",
    "activate",
    "approve",
    "cancel",
    "create",
    "deactivate",
    "delete",
    "download",
    "execute",
    "get",
    "list",
    "login",
    "logout",
    "refresh",
    "register",
    "reject",
    "reset",
    "run",
    "search",
    "start",
    "stop",
    "update",
    "upload",
}

# 允许使用单数形式的特殊资源段
ALLOWED_SINGLETON_SEGMENTS = {"current", "health", "password"}

# 允许静态资源段超过两层的特殊路径
ALLOWED_DEEP_PATHS = {"/api/users/current/password"}

# MCP 错误响应必须引用的公共错误 schema 相对路径后缀
ERROR_SCHEMA_SUFFIX = "common/error.schema.json"

# HTTP 错误响应必须引用的错误消息 schema 相对路径后缀
ERROR_MESSAGE_SCHEMA_SUFFIX = "common/error-message.schema.json"

# 401 未登录响应组件的固定描述，未携带 accessToken 或 accessToken 解析失败
UNAUTHENTICATED_DESCRIPTION = "未登录：未携带 accessToken 或 accessToken 解析失败"

# 403 登录过期响应组件的固定描述，accessToken 解析成功但 JWT 过期或会话版本失效
LOGIN_EXPIRED_DESCRIPTION = "登录过期：accessToken 解析成功但 JWT 已过期或会话版本失效"

# 免鉴权刷新会话操作，以 refreshToken 作为登录凭证，必须声明 401 与 403
REFRESH_SESSION_OPERATION_ID = "refreshCurrentSession"

# POST 创建类操作允许返回 201/202 响应体的 operationId 白名单
POST_BODY_ALLOWED_OPERATION_IDS = {"createSession", "createInvitation"}

# POST 动作类操作允许仅返回 204 无响应体的 operationId 白名单
POST_NO_CONTENT_ALLOWED_OPERATION_IDS = {
    "createRegistrationEmailCode",
    "createPasswordResetEmailCode",
    "createPasswordReset",
}

# PATCH 操作允许返回 200 响应体的 operationId 白名单
PATCH_BODY_ALLOWED_OPERATION_IDS = {"refreshCurrentSession"}

# PATCH 局部更新唯一允许的请求体媒体类型
MERGE_PATCH_MEDIA_TYPE = "application/merge-patch+json"

# Apifox 目录分层规则：<服务目录名>/<feature 目录名>，至少两级，每段小写 kebab-case
_APIFOX_FOLDER_PATTERN = re.compile(r"^[a-z][a-z0-9-]*(/[a-z][a-z0-9-]*)+$")


def load_tools(contracts_dir: Path) -> list[dict[str, Any]]:
    """加载全部 MCP 工具契约。

    参数：
        contracts_dir: 契约根目录。
    返回：
        按文件名排序的工具契约 JSON 对象列表。
    """
    tools_dir = Path(contracts_dir) / "mcp" / "tools"
    tools: list[dict[str, Any]] = []
    for path in sorted(tools_dir.glob("*.json")):
        tools.append(json.loads(path.read_text(encoding="utf-8")))
    return tools


def tools_by_service(contracts_dir: Path, service: str) -> list[dict[str, Any]]:
    """筛选指定服务的工具契约并按工具名排序。

    参数：
        contracts_dir: 契约根目录。
        service: 服务标识，例如 ``mcp-code``。
    返回：
        属于该服务的工具契约列表。
    """
    tools = [tool for tool in load_tools(contracts_dir) if tool.get("service") == service]
    return sorted(tools, key=lambda tool: tool["name"])


def _errors_from_validator(validator: Draft202012Validator, instance: Any, label: str) -> list[str]:
    """将 jsonschema 校验错误整理为可读字符串列表。

    参数：
        validator: 已加载 schema 的校验器。
        instance: 待校验的数据对象。
        label: 错误消息前缀，用于标识来源文件或片段。
    返回：
        形如 ``label: 路径: 错误信息`` 的错误列表，按字段路径排序保证输出稳定。
    """
    errors: list[str] = []
    for error in sorted(validator.iter_errors(instance), key=lambda e: list(e.absolute_path)):
        # 空路径表示错误发生在根对象上
        location = "/".join(str(part) for part in error.absolute_path) or "<root>"
        errors.append(f"{label}: {location}: {error.message}")
    return errors


def _resolve_local_ref(openapi: dict[str, Any], ref: str) -> Any:
    """解析 OpenAPI 文档内的本地 JSON Pointer 引用。

    参数：
        openapi: 完整的 OpenAPI 文档对象。
        ref: 形如 ``#/components/...`` 的本地引用。
    返回：
        引用指向的对象；引用非本地或路径不存在时返回 None。
    """
    # 仅支持文档内引用，外部引用直接视为无法解析
    if not ref.startswith("#/"):
        return None
    current: Any = openapi
    for part in ref[2:].split("/"):
        if not isinstance(current, dict) or part not in current:
            return None
        current = current[part]
    return current


def _response_schema_refs(openapi: dict[str, Any], response: Any) -> list[str]:
    """提取响应对象中各媒体类型 schema 的 ``$ref``。

    参数：
        openapi: 完整的 OpenAPI 文档对象，用于解析响应级 ``$ref``。
        response: 响应定义，可能是内联对象或 ``$ref`` 引用。
    返回：
        响应 content 下各媒体类型 schema 的引用字符串列表。
    """
    if isinstance(response, dict) and "$ref" in response:
        response = _resolve_local_ref(openapi, str(response["$ref"]))
    if not isinstance(response, dict):
        return []
    refs: list[str] = []
    content = response.get("content")
    if isinstance(content, dict):
        for media in content.values():
            if isinstance(media, dict):
                schema = media.get("schema")
                if isinstance(schema, dict) and "$ref" in schema:
                    refs.append(str(schema["$ref"]))
    return refs


def _is_error_schema_ref(ref: str, suffix: str) -> bool:
    """判断 schema 引用是否指向指定的公共错误 schema。

    参数：
        ref: schema 引用字符串。
        suffix: 目标 schema 相对路径后缀。
    返回：
        规范化路径后以指定后缀结尾时返回 True。
    """
    return ref.replace("\\", "/").endswith(suffix)


def _resolve_response(openapi: dict[str, Any], response: Any) -> Any:
    """解析响应对象中的本地 ``$ref`` 引用。

    参数：
        openapi: 完整的 OpenAPI 文档对象。
        response: 响应定义，可能是内联对象或 ``$ref`` 引用。
    返回：
        解析后的响应对象；无法解析时返回 None。
    """
    if isinstance(response, dict) and "$ref" in response:
        return _resolve_local_ref(openapi, str(response["$ref"]))
    return response


def _declares_content(openapi: dict[str, Any], response: Any) -> bool:
    """判断响应是否声明了响应体 content。

    参数：
        openapi: 完整的 OpenAPI 文档对象，用于解析响应 ``$ref``。
        response: 响应定义，可能是内联对象或 ``$ref`` 引用。
    返回：
        响应解析后存在非空 content 映射时返回 True。
    """
    resolved = _resolve_response(openapi, response)
    return isinstance(resolved, dict) and bool(resolved.get("content"))


def _check_error_responses(
    openapi: dict[str, Any],
    path: str,
    method: str,
    responses: dict[str, Any],
    suffix: str,
) -> list[str]:
    """校验 4xx 与 5xx 响应是否引用指定错误 schema 且媒体类型为 application/json。

    参数：
        openapi: 完整的 OpenAPI 文档对象，用于解析响应 ``$ref``。
        path: 操作所属路径。
        method: 小写 HTTP 方法名。
        responses: 操作的 responses 对象。
        suffix: 必须引用的错误 schema 相对路径后缀。
    返回：
        错误响应引用或媒体类型不符合要求时产生的错误消息列表。
    """
    errors: list[str] = []
    for key in sorted(str(k) for k in responses):
        # 仅检查 4xx / 5xx 错误响应
        if not key or key[0] not in "45":
            continue
        refs = _response_schema_refs(openapi, responses.get(key))
        if not any(_is_error_schema_ref(ref, suffix) for ref in refs):
            errors.append(f"paths {path} {method} {key}: response must reference {suffix}")
        # 错误响应体媒体类型仅允许 application/json
        response = _resolve_response(openapi, responses.get(key))
        content = response.get("content") if isinstance(response, dict) else None
        if isinstance(content, dict):
            for media_type in sorted(str(media) for media in content):
                if media_type != "application/json":
                    errors.append(
                        f"paths {path} {method} {key}: error response media type must be application/json"
                    )
    return errors


def _request_body_content(
    openapi: dict[str, Any], operation: dict[str, Any]
) -> dict[str, Any]:
    """解析操作请求体中的 content 映射。

    参数：
        openapi: 完整的 OpenAPI 文档对象，用于解析请求体 ``$ref``。
        operation: 操作定义对象。
    返回：
        content 映射；缺失或格式非法时返回空字典。
    """
    request_body = operation.get("requestBody")
    if isinstance(request_body, dict) and "$ref" in request_body:
        request_body = _resolve_local_ref(openapi, str(request_body["$ref"]))
    if not isinstance(request_body, dict):
        return {}
    content = request_body.get("content")
    return content if isinstance(content, dict) else {}


def _has_idempotency_key(openapi: dict[str, Any], operation: dict[str, Any]) -> bool:
    """判断操作是否声明了 Idempotency-Key 请求头参数。

    参数：
        openapi: 完整的 OpenAPI 文档对象，用于解析参数 ``$ref``。
        operation: 操作定义对象。
    返回：
        存在名称恰为 Idempotency-Key 的参数时返回 True。
    """
    parameters = operation.get("parameters") or []
    if not isinstance(parameters, list):
        return False
    for parameter in parameters:
        if isinstance(parameter, dict) and "$ref" in parameter:
            parameter = _resolve_local_ref(openapi, str(parameter["$ref"]))
        if isinstance(parameter, dict) and parameter.get("name") == "Idempotency-Key":
            return True
    return False


def _has_authorization_header(openapi: dict[str, Any], operation: dict[str, Any]) -> bool:
    """判断操作是否声明了 Authorization 请求头参数。

    参数：
        openapi: 完整的 OpenAPI 文档对象，用于解析参数 ``$ref``。
        operation: 操作定义对象。
    返回：
        存在名称为 Authorization 的 header 参数时返回 True。
    """
    parameters = operation.get("parameters") or []
    if not isinstance(parameters, list):
        return False
    for parameter in parameters:
        if isinstance(parameter, dict) and "$ref" in parameter:
            parameter = _resolve_local_ref(openapi, str(parameter["$ref"]))
        if (
            isinstance(parameter, dict)
            and parameter.get("name") == "Authorization"
            and parameter.get("in") == "header"
        ):
            return True
    return False


def _is_detail_path(path: str) -> bool:
    """判断路径是否为单资源详情路径，即最后一个路径段是路径参数。

    参数：
        path: OpenAPI 中的路径字符串。
    返回：
        末段为 ``{param}`` 形式时返回 True。
    """
    last_segment = path.rstrip("/").rsplit("/", 1)[-1]
    return last_segment.startswith("{") and last_segment.endswith("}")


def _check_detail_get_cache(
    openapi: dict[str, Any], path: str, responses: dict[str, Any]
) -> list[str]:
    """校验单资源详情 GET 是否声明 304 响应与 ETag 响应头。

    参数：
        openapi: 完整的 OpenAPI 文档对象，用于解析响应 ``$ref``。
        path: 操作所属路径。
        responses: 操作的 responses 对象。
    返回：
        缺少 304 响应或 ETag 响应头时产生的错误消息列表。
    """
    errors: list[str] = []
    keys = {str(key) for key in responses}
    if "304" not in keys:
        errors.append(f"paths {path} get: detail GET must declare 304 response")
        return errors
    response = _resolve_response(openapi, responses.get("304"))
    headers = response.get("headers") if isinstance(response, dict) else None
    if not isinstance(headers, dict) or "ETag" not in headers:
        errors.append(f"paths {path} get: 304 response must declare ETag header")
    return errors


def _check_auth_components(openapi: dict[str, Any]) -> list[str]:
    """校验 401 与 403 公共响应组件的固定描述与错误消息 schema 引用。

    参数：
        openapi: 完整的 OpenAPI 文档对象。
    返回：
        响应组件缺失、描述漂移或 schema 引用不符合要求时产生的错误消息列表。
    """
    errors: list[str] = []
    components = openapi.get("components") or {}
    responses = components.get("responses") if isinstance(components, dict) else None
    if not isinstance(responses, dict):
        return ["components.responses: must be an object"]
    expected = (
        ("Unauthenticated", UNAUTHENTICATED_DESCRIPTION),
        ("LoginExpired", LOGIN_EXPIRED_DESCRIPTION),
    )
    for name, description in expected:
        response = responses.get(name)
        if not isinstance(response, dict):
            errors.append(f"components.responses.{name}: missing")
            continue
        if response.get("description") != description:
            errors.append(
                f"components.responses.{name}: description must be {description}"
            )
        refs = _response_schema_refs(openapi, response)
        if not any(_is_error_schema_ref(ref, ERROR_MESSAGE_SCHEMA_SUFFIX) for ref in refs):
            errors.append(
                f"components.responses.{name}: content must reference {ERROR_MESSAGE_SCHEMA_SUFFIX}"
            )
    return errors


def _check_auth_responses(
    openapi: dict[str, Any],
    path: str,
    method: str,
    operation: dict[str, Any],
    responses: dict[str, Any],
) -> list[str]:
    """校验操作对 401 与 403 响应的成对声明与固定组件引用。

    规则：401 与 403 必须同时存在或同时不存在；存在时只能引用固定公共组件；
    携带 Authorization 请求头的操作必须同时声明 401 与 403；未携带 Authorization 的操作
    不得声明 401 或 403，刷新会话操作以 refreshToken 为凭证例外且必须同时声明。

    参数：
        openapi: 完整的 OpenAPI 文档对象，用于解析参数引用。
        path: 操作所属路径。
        method: 小写 HTTP 方法名。
        operation: 操作定义对象。
        responses: 操作的 responses 对象。
    返回：
        401 与 403 声明或引用不符合要求时产生的错误消息列表。
    """
    if path.startswith("/api/mcp"):
        return []
    errors: list[str] = []
    keys = {str(key) for key in responses}
    has_401 = "401" in keys
    has_403 = "403" in keys
    if has_401 != has_403:
        errors.append(f"paths {path} {method}: 401 and 403 must be declared together")
    if has_401 and responses.get("401") != {
        "$ref": "#/components/responses/Unauthenticated"
    }:
        errors.append(
            f"paths {path} {method} 401: must reference #/components/responses/Unauthenticated"
        )
    if has_403 and responses.get("403") != {
        "$ref": "#/components/responses/LoginExpired"
    }:
        errors.append(
            f"paths {path} {method} 403: must reference #/components/responses/LoginExpired"
        )
    operation_id = str(operation.get("operationId") or "")
    requires_auth = _has_authorization_header(openapi, operation)
    if operation_id == REFRESH_SESSION_OPERATION_ID:
        if not (has_401 and has_403):
            errors.append(
                f"paths {path} {method}: refresh operation must declare 401 and 403"
            )
    elif requires_auth:
        if not (has_401 and has_403):
            errors.append(
                f"paths {path} {method}: authorized operation must declare 401 and 403"
            )
    elif has_401 or has_403:
        errors.append(
            f"paths {path} {method}: operation without Authorization must not declare 401 or 403"
        )
    return errors


def _check_path(path: str) -> list[str]:
    """校验单条 OpenAPI 路径是否符合 RESTful 规范。

    参数：
        path: OpenAPI 中的路径字符串。
    返回：
        该路径违反规范产生的错误消息列表。
    """
    errors: list[str] = []
    # MCP 协议端点不纳入 RESTful 规范约束
    if path.startswith("/api/mcp"):
        return errors
    if not path.startswith("/api/") and path != "/api":
        errors.append(f"paths {path}: must start with /api")
        return errors
    # 去掉前缀后按 / 切分为路径段，忽略空段
    remainder = path[len("/api") :].strip("/")
    segments = [segment for segment in remainder.split("/") if segment]
    static_segments: list[str] = []
    for segment in segments:
        # 以花括号包裹的段视为路径参数
        if segment.startswith("{") or segment.endswith("}"):
            if not re.fullmatch(r"\{[A-Za-z][A-Za-z0-9]*\}", segment):
                errors.append(f"paths {path}: invalid path parameter segment '{segment}'")
            continue
        static_segments.append(segment)
        if not re.fullmatch(r"[a-z][a-z0-9-]*", segment):
            errors.append(f"paths {path}: segment '{segment}' is not lowercase kebab-case")
        elif segment in VERB_SEGMENTS:
            errors.append(f"paths {path}: verb segment '{segment}' is not allowed")
        elif not segment.endswith("s") and segment not in ALLOWED_SINGLETON_SEGMENTS:
            errors.append(f"paths {path}: collection resource '{segment}' must be plural")
    # 静态资源段最多两层，避免过度嵌套；特殊路径白名单除外
    if len(static_segments) > 2 and path not in ALLOWED_DEEP_PATHS:
        errors.append(f"paths {path}: nesting depth {len(static_segments)} exceeds 2")
    return errors


def _check_operation(
    openapi: dict[str, Any], path: str, method: str, operation: dict[str, Any]
) -> list[str]:
    """校验单个 HTTP 操作的状态码、请求体与响应体约定。

    覆盖鉴权参数、GET 请求体与详情缓存、PATCH 请求体媒体类型与 2xx 仅允许 204、
    DELETE 2xx 不返回响应体、POST 201/202 响应体白名单以及 4xx/5xx 错误响应约定。

    参数：
        openapi: 完整的 OpenAPI 文档对象，用于解析响应 ``$ref``。
        path: 操作所属路径。
        method: 小写 HTTP 方法名。
        operation: 操作定义对象。
    返回：
        该操作违反规范产生的错误消息列表。
    """
    errors: list[str] = []
    responses = operation.get("responses") or {}
    if not isinstance(responses, dict):
        return [f"paths {path} {method}: responses must be an object"]
    # MCP 协议端点不纳入 RESTful 规范约束，但错误响应仍必须引用 MCP 错误 schema
    if path.startswith("/api/mcp"):
        return _check_error_responses(openapi, path, method, responses, ERROR_SCHEMA_SUFFIX)
    keys = {str(key) for key in responses}
    # 需要鉴权的操作必须声明 Authorization 请求头参数，保证 Apifox 同步时能自动挂载令牌与刷新脚本
    security = operation.get("security")
    requires_auth = not (isinstance(security, list) and len(security) == 0)
    if requires_auth and not _has_authorization_header(openapi, operation):
        errors.append(
            f"paths {path} {method}: protected operation must declare Authorization header parameter"
        )
    if method == "get" and "requestBody" in operation:
        errors.append(f"paths {path} get: requestBody is not allowed")
    if method == "get" and _is_detail_path(path):
        errors.extend(_check_detail_get_cache(openapi, path, responses))
    operation_id = str(operation.get("operationId") or "")
    if method == "patch":
        content = _request_body_content(openapi, operation)
        if set(content.keys()) != {MERGE_PATCH_MEDIA_TYPE}:
            errors.append(
                f"paths {path} patch: requestBody media type must be {MERGE_PATCH_MEDIA_TYPE}"
            )
        # 局部更新成功响应仅允许 204，且 204 不得声明响应体；刷新令牌等白名单操作除外
        for status_code in sorted(key for key in keys if key.startswith("2")):
            if status_code != "204" and operation_id not in PATCH_BODY_ALLOWED_OPERATION_IDS:
                errors.append(f"paths {path} patch: 2xx response must be 204")
            if status_code == "204" and _declares_content(openapi, responses.get(status_code)):
                errors.append(f"paths {path} patch: 204 response must not declare content")
    if method == "post":
        # 携带 Idempotency-Key 的创建类 POST 必须声明 422 幂等冲突响应
        if _has_idempotency_key(openapi, operation) and "422" not in keys:
            errors.append(
                f"paths {path} post: Idempotency-Key operation must declare 422 response"
            )
        # POST 创建类操作必须声明 201 或 202，并携带 Location 响应头；动作类白名单可仅返回 204
        if operation_id not in POST_NO_CONTENT_ALLOWED_OPERATION_IDS:
            created = [status_code for status_code in ("201", "202") if status_code in keys]
            if not created:
                errors.append(f"paths {path} post: must declare 201 or 202 response")
            else:
                has_location = False
                for status_code in created:
                    response = _resolve_response(openapi, responses.get(status_code))
                    if isinstance(response, dict):
                        headers = response.get("headers") or {}
                        if isinstance(headers, dict) and "Location" in headers:
                            has_location = True
                if not has_location:
                    errors.append(
                        f"paths {path} post: 201/202 response must declare Location header"
                    )
                # 除白名单操作外，201 与 202 响应不得声明响应体
                if operation_id not in POST_BODY_ALLOWED_OPERATION_IDS:
                    for status_code in created:
                        if _declares_content(openapi, responses.get(status_code)):
                            errors.append(
                                f"paths {path} post: 201/202 response must not declare content"
                            )
    if method == "delete":
        if "204" not in keys and "202" not in keys:
            errors.append(f"paths {path} delete: must declare 204 or 202 response")
        # DELETE 的 2xx 响应不得声明响应体
        for status_code in sorted(key for key in keys if key.startswith("2")):
            if _declares_content(openapi, responses.get(status_code)):
                errors.append(f"paths {path} delete: 2xx response must not declare content")
    errors.extend(
        _check_error_responses(openapi, path, method, responses, ERROR_MESSAGE_SCHEMA_SUFFIX)
    )
    return errors


def check_openapi_restful(openapi: dict[str, Any]) -> list[str]:
    """对整个 OpenAPI 文档执行 RESTful 规范校验。

    参数：
        openapi: 解析后的 OpenAPI 文档对象。
    返回：
        所有路径与操作违反规范产生的错误消息列表。
    """
    errors: list[str] = []
    errors.extend(_check_auth_components(openapi))
    paths = openapi.get("paths") or {}
    if not isinstance(paths, dict):
        return ["openapi: paths must be an object"]
    for path, item in paths.items():
        errors.extend(_check_path(path))
        if not isinstance(item, dict):
            errors.append(f"paths {path}: path item must be an object")
            continue
        for method, operation in item.items():
            # 跳过非 HTTP 方法字段（如 parameters、summary）
            if method.lower() not in HTTP_METHODS or not isinstance(operation, dict):
                continue
            lowered = method.lower()
            errors.extend(_check_operation(openapi, path, lowered, operation))
            responses = operation.get("responses")
            if isinstance(responses, dict):
                errors.extend(
                    _check_auth_responses(openapi, path, lowered, operation, responses)
                )
    return errors


def _check_tools(contracts_dir: Path) -> list[str]:
    """校验 MCP 工具契约文件。

    参数：
        contracts_dir: 契约根目录。
    返回：
        工具契约在 schema、命名、去重与服务名方面产生的错误列表。
    """
    errors: list[str] = []
    schema = json.loads((contracts_dir / "mcp" / "tool.schema.json").read_text(encoding="utf-8"))
    validator = Draft202012Validator(schema)
    tools_dir = contracts_dir / "mcp" / "tools"
    # 记录已出现的工具名到相对文件路径的映射，用于检测重名
    seen_names: dict[str, str] = {}
    for path in sorted(tools_dir.glob("*.json")):
        rel = path.relative_to(contracts_dir).as_posix()
        try:
            tool = json.loads(path.read_text(encoding="utf-8"))
        except json.JSONDecodeError as exc:
            errors.append(f"{rel}: invalid json: {exc}")
            continue
        errors.extend(_errors_from_validator(validator, tool, rel))
        if not isinstance(tool, dict):
            continue
        name = tool.get("name")
        if isinstance(name, str):
            if name != path.stem:
                errors.append(f"{rel}: name '{name}' does not match file name '{path.stem}'")
            if name in seen_names:
                errors.append(f"{rel}: duplicate tool name '{name}' also in {seen_names[name]}")
            else:
                seen_names[name] = rel
        service = tool.get("service")
        if isinstance(service, str) and service not in SERVICES:
            errors.append(f"{rel}: unknown service '{service}'")
    return errors


def _check_errors(contracts_dir: Path) -> list[str]:
    """校验公共错误示例与错误码定义的完整性。

    参数：
        contracts_dir: 契约根目录。
    返回：
        错误示例在 schema、retryable 一致性及错误码覆盖方面产生的错误列表。
    """
    errors: list[str] = []
    schema_path = contracts_dir / "common" / "error.schema.json"
    schema = json.loads(schema_path.read_text(encoding="utf-8"))
    validator = Draft202012Validator(schema)
    examples_path = contracts_dir / "common" / "examples" / "errors.json"
    rel = examples_path.relative_to(contracts_dir).as_posix()
    samples = json.loads(examples_path.read_text(encoding="utf-8"))
    for index, sample in enumerate(samples):
        errors.extend(_errors_from_validator(validator, sample, f"{rel}[{index}]"))
        # 示例中 retryable 必须与错误码表中的定义一致
        if isinstance(sample, dict) and sample.get("code") in ERROR_CODES:
            _, retryable = ERROR_CODES[sample["code"]]
            if sample.get("retryable") != retryable:
                errors.append(f"{rel}[{index}]: retryable mismatch for {sample.get('code')}")
    covered = {sample.get("code") for sample in samples if isinstance(sample, dict)}
    missing = sorted(set(ERROR_CODES) - covered)
    if missing:
        errors.append(f"{rel}: missing error codes {', '.join(missing)}")
    return errors


def _check_events(contracts_dir: Path) -> list[str]:
    """校验事件示例符合事件信封与 payload schema。

    参数：
        contracts_dir: 契约根目录。
    返回：
        事件示例在 JSON 解析、信封结构、事件类型及 payload 方面产生的错误列表。
    """
    errors: list[str] = []
    envelope_schema = json.loads(
        (contracts_dir / "events" / "event-envelope.schema.json").read_text(encoding="utf-8")
    )
    envelope_validator = Draft202012Validator(envelope_schema)
    payload_validators: dict[str, Draft202012Validator] = {}
    for schema_event_type, filename in PAYLOAD_SCHEMAS.items():
        schema = json.loads(
            (contracts_dir / "events" / "payloads" / filename).read_text(encoding="utf-8")
        )
        payload_validators[schema_event_type] = Draft202012Validator(schema)
    for path in sorted((contracts_dir / "events" / "examples").glob("*.json")):
        rel = path.relative_to(contracts_dir).as_posix()
        try:
            event = json.loads(path.read_text(encoding="utf-8"))
        except json.JSONDecodeError as exc:
            errors.append(f"{rel}: invalid json: {exc}")
            continue
        errors.extend(_errors_from_validator(envelope_validator, event, rel))
        if not isinstance(event, dict):
            continue
        event_type = event.get("type")
        # 未登记的事件类型无法匹配 payload schema，直接报错并跳过后续校验
        if event_type not in payload_validators:
            errors.append(f"{rel}: unknown event type '{event_type}'")
            continue
        payload = event.get("payload")
        errors.extend(_errors_from_validator(payload_validators[event_type], payload, f"{rel}#payload"))
    return errors


def _check_logs(contracts_dir: Path) -> list[str]:
    """校验统一 JSON 日志 schema 与样例覆盖范围。

    参数：
        contracts_dir: 契约根目录。
    返回：
        日志 schema 加载、样例校验与覆盖场景缺失产生的错误列表。
    """
    errors: list[str] = []
    schema_path = contracts_dir / "common" / "log.schema.json"
    schema_rel = schema_path.relative_to(contracts_dir).as_posix()
    try:
        schema = json.loads(schema_path.read_text(encoding="utf-8"))
        validator = Draft202012Validator(schema)
    except Exception as exc:  # noqa: BLE001
        return [f"{schema_rel}: invalid schema: {exc}"]
    examples_path = contracts_dir / "common" / "examples" / "logs.json"
    rel = examples_path.relative_to(contracts_dir).as_posix()
    try:
        samples = json.loads(examples_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        return [f"{rel}: invalid json: {exc}"]
    if not isinstance(samples, list):
        return [f"{rel}: must be an array"]
    for index, sample in enumerate(samples):
        errors.extend(_errors_from_validator(validator, sample, f"{rel}[{index}]"))
    valid_samples = [sample for sample in samples if isinstance(sample, dict)]
    covered_services = {sample.get("service") for sample in valid_samples}
    missing_services = [service for service in LOG_SERVICES if service not in covered_services]
    if missing_services:
        errors.append(f"{rel}: missing services {', '.join(missing_services)}")
    # 样例必须覆盖带 trace、无 trace、带 error 对象与带附加字段四类场景
    has_trace = any(
        isinstance(sample.get("traceId"), str) and isinstance(sample.get("step"), int)
        for sample in valid_samples
    )
    has_no_trace = any("traceId" not in sample and "step" not in sample for sample in valid_samples)
    has_error = any(isinstance(sample.get("error"), dict) for sample in valid_samples)
    has_extra = any(
        any(key not in LOG_STANDARD_FIELDS for key in sample) for sample in valid_samples
    )
    if not has_trace:
        errors.append(f"{rel}: missing trace sample")
    if not has_no_trace:
        errors.append(f"{rel}: missing no-trace sample")
    if not has_error:
        errors.append(f"{rel}: missing error sample")
    if not has_extra:
        errors.append(f"{rel}: missing additional field sample")
    return errors


def _check_asyncapi(contracts_dir: Path) -> list[str]:
    """校验 AsyncAPI 文档的版本与事件流频道定义。

    参数：
        contracts_dir: 契约根目录。
    返回：
        AsyncAPI 文档在 YAML 解析、版本、频道及消息集合方面产生的错误列表。
    """
    errors: list[str] = []
    path = contracts_dir / "events" / "asyncapi.yaml"
    rel = path.relative_to(contracts_dir).as_posix()
    try:
        document = yaml.safe_load(path.read_text(encoding="utf-8"))
    except yaml.YAMLError as exc:
        return [f"{rel}: invalid yaml: {exc}"]
    if not isinstance(document, dict):
        return [f"{rel}: must be a mapping"]
    if document.get("asyncapi") != "3.0.0":
        errors.append(f"{rel}: asyncapi must be 3.0.0")
    channels = document.get("channels") or {}
    # 查找地址为 events.stream 的频道定义
    stream = None
    for channel in channels.values():
        if isinstance(channel, dict) and channel.get("address") == "events.stream":
            stream = channel
            break
    if stream is None:
        errors.append(f"{rel}: missing channel with address events.stream")
        return errors
    components = document.get("components") or {}
    messages = components.get("messages") or {}
    names: set[str] = set()
    channel_messages = stream.get("messages") or {}
    for message in channel_messages.values():
        # 频道消息通常通过 $ref 引用 components.messages，这里解析出真实消息对象
        if isinstance(message, dict) and "$ref" in message:
            ref = str(message["$ref"])
            key = ref.rsplit("/", 1)[-1]
            message = messages.get(key) if isinstance(messages, dict) else None
        if isinstance(message, dict) and isinstance(message.get("name"), str):
            names.add(message["name"])
    missing = [event_type for event_type in EVENT_TYPES if event_type not in names]
    extra = sorted(names - set(EVENT_TYPES))
    if missing:
        errors.append(f"{rel}: channel events.stream missing messages {', '.join(missing)}")
    if extra:
        errors.append(f"{rel}: channel events.stream has unknown messages {', '.join(extra)}")
    return errors


def _check_openapi(contracts_dir: Path) -> list[str]:
    """校验 HTTP OpenAPI 文档的结构与通用约定。

    参数：
        contracts_dir: 契约根目录。
    返回：
        OpenAPI 文档在 YAML 解析、版本、安全方案、服务器、操作字段及响应方面产生的错误列表。
    """
    errors: list[str] = []
    path = contracts_dir / "http" / "openapi.yaml"
    rel = path.relative_to(contracts_dir).as_posix()
    try:
        document = yaml.safe_load(path.read_text(encoding="utf-8"))
    except yaml.YAMLError as exc:
        return [f"{rel}: invalid yaml: {exc}"]
    if not isinstance(document, dict):
        return [f"{rel}: must be a mapping"]
    version = str(document.get("openapi", ""))
    if not version.startswith("3.1."):
        errors.append(f"{rel}: openapi must be 3.1.x")
    security_schemes = (document.get("components") or {}).get("securitySchemes") or {}
    if not isinstance(security_schemes, dict) or "bearerAuth" not in security_schemes:
        errors.append(f"{rel}: components.securitySchemes must declare bearerAuth")
    servers = document.get("servers") or []
    urls = {server.get("url") for server in servers if isinstance(server, dict)}
    if "http://localhost:8080" not in urls:
        errors.append(f"{rel}: servers must include http://localhost:8080")
    paths = document.get("paths") or {}
    if isinstance(paths, dict):
        for path_key, item in paths.items():
            if not isinstance(item, dict):
                continue
            for method, operation in item.items():
                # 跳过非 HTTP 方法字段
                if method.lower() not in HTTP_METHODS or not isinstance(operation, dict):
                    continue
                label = f"{rel}: {method.upper()} {path_key}"
                for field in ("operationId", "tags", "summary"):
                    if not operation.get(field):
                        errors.append(f"{label}: missing {field}")
                # Apifox 目录分层：每个操作必须声明合法的多级目录路径
                folder = operation.get("x-apifox-folder")
                if not folder:
                    errors.append(f"{label}: missing x-apifox-folder")
                elif not isinstance(folder, str) or not _APIFOX_FOLDER_PATTERN.match(folder):
                    errors.append(f"{label}: invalid x-apifox-folder")
                responses = operation.get("responses") or {}
                keys = {str(key) for key in responses} if isinstance(responses, dict) else set()
                if not any(key.startswith("2") for key in keys):
                    errors.append(f"{label}: missing success response")
                # 未实现接口统一返回 501，契约中必须显式声明
                if "501" not in keys:
                    errors.append(f"{label}: missing 501 response")
    errors.extend(f"{rel}: {error}" for error in check_openapi_restful(document))
    return errors


def check_contracts(contracts_dir: Path) -> list[str]:
    """契约校验总入口。

    参数：
        contracts_dir: 契约根目录。
    返回：
        汇总工具、错误、事件、日志、AsyncAPI、OpenAPI 六类校验后的全部错误消息。
    """
    contracts_dir = Path(contracts_dir)
    errors: list[str] = []
    errors.extend(_check_tools(contracts_dir))
    errors.extend(_check_errors(contracts_dir))
    errors.extend(_check_events(contracts_dir))
    errors.extend(_check_logs(contracts_dir))
    errors.extend(_check_asyncapi(contracts_dir))
    errors.extend(_check_openapi(contracts_dir))
    return errors
