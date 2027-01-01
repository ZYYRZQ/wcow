from __future__ import annotations

import copy
import json
from pathlib import Path
from typing import Any

import yaml
from jsonschema import Draft202012Validator

from wcow_tools.contracts import (
    _APIFOX_FOLDER_PATTERN,
    ERROR_CODES,
    EVENT_TYPES,
    LOG_LEVELS,
    LOG_SERVICES,
    PAYLOAD_SCHEMAS,
    SERVICES,
    _check_logs,
    _check_openapi,
    check_contracts,
    check_openapi_restful,
    load_tools,
    tools_by_service,
)

REPO_ROOT = Path(__file__).resolve().parents[3]
CONTRACTS = REPO_ROOT / "contracts"
FIXTURES = Path(__file__).resolve().parent / "fixtures" / "contracts_invalid"


def _load_schema(relative: str) -> dict[str, Any]:
    return json.loads((CONTRACTS / relative).read_text(encoding="utf-8"))


def _load_openapi() -> dict[str, Any]:
    document = yaml.safe_load((CONTRACTS / "http" / "openapi.yaml").read_text(encoding="utf-8"))
    assert isinstance(document, dict)
    return document


def _validator(schema: dict[str, Any]) -> Draft202012Validator:
    return Draft202012Validator(schema)


def test_ct01_tool_descriptors_valid() -> None:
    schema = _load_schema("mcp/tool.schema.json")
    tools = load_tools(CONTRACTS)
    assert len(tools) == 12
    for tool in tools:
        assert list(_validator(schema).iter_errors(tool)) == []


def test_ct02_tool_name_and_service() -> None:
    for path in sorted((CONTRACTS / "mcp" / "tools").glob("*.json")):
        tool = json.loads(path.read_text(encoding="utf-8"))
        assert tool["name"] == path.stem
        assert tool["service"] in SERVICES


def test_ct03_tools_by_service_counts() -> None:
    assert len(tools_by_service(CONTRACTS, "mcp-code")) == 6
    assert len(tools_by_service(CONTRACTS, "mcp-intel")) == 3
    assert len(tools_by_service(CONTRACTS, "mcp-sandbox")) == 2
    assert len(tools_by_service(CONTRACTS, "gateway")) == 1


def test_ct04_error_samples_valid() -> None:
    schema = _load_schema("common/error.schema.json")
    samples = json.loads(
        (CONTRACTS / "common" / "examples" / "errors.json").read_text(encoding="utf-8")
    )
    assert len(samples) == 19
    assert {sample["code"] for sample in samples} == set(ERROR_CODES)
    for sample in samples:
        assert list(_validator(schema).iter_errors(sample)) == []


def test_ct04b_error_message_schema_valid() -> None:
    schema = _load_schema("common/error-message.schema.json")
    assert schema["$id"] == "https://wcow.local/contracts/common/error-message.schema.json"
    assert schema["type"] == "object"
    assert schema["required"] == ["message"]
    assert schema["additionalProperties"] is False
    validator = _validator(schema)
    assert list(validator.iter_errors({"message": "资源不存在"})) == []
    assert list(validator.iter_errors({})) != []
    assert list(validator.iter_errors({"message": "资源不存在", "code": "NOT_FOUND"})) != []
    assert list(validator.iter_errors({"message": ""})) != []


def test_ct05_event_samples_valid() -> None:
    envelope = _load_schema("events/event-envelope.schema.json")
    examples = sorted((CONTRACTS / "events" / "examples").glob("*.json"))
    assert len(examples) == 6
    for path in examples:
        event = json.loads(path.read_text(encoding="utf-8"))
        assert list(_validator(envelope).iter_errors(event)) == []
        payload_schema = _load_schema(f"events/payloads/{PAYLOAD_SCHEMAS[event['type']]}")
        assert list(_validator(payload_schema).iter_errors(event["payload"])) == []


def test_ct06_event_unknown_type_fails() -> None:
    envelope = _load_schema("events/event-envelope.schema.json")
    event = json.loads((FIXTURES / "bad_event_unknown_type.json").read_text(encoding="utf-8"))
    assert list(_validator(envelope).iter_errors(event)) != []


def test_ct07_event_seq_zero_fails() -> None:
    envelope = _load_schema("events/event-envelope.schema.json")
    event = json.loads((FIXTURES / "bad_event_seq_zero.json").read_text(encoding="utf-8"))
    assert list(_validator(envelope).iter_errors(event)) != []


def test_ct08_event_missing_schema_version_fails() -> None:
    envelope = _load_schema("events/event-envelope.schema.json")
    event = json.loads((FIXTURES / "bad_event_missing_version.json").read_text(encoding="utf-8"))
    assert list(_validator(envelope).iter_errors(event)) != []


def test_ct09_event_payload_mismatch_fails() -> None:
    event = json.loads((FIXTURES / "bad_event_payload_mismatch.json").read_text(encoding="utf-8"))
    payload_schema = _load_schema(f"events/payloads/{PAYLOAD_SCHEMAS[event['type']]}")
    assert list(_validator(payload_schema).iter_errors(event["payload"])) != []


def test_ct10_openapi_structure_and_restful() -> None:
    document = _load_openapi()
    assert str(document["openapi"]).startswith("3.1.")
    operations = 0
    for path, item in document["paths"].items():
        for method, operation in item.items():
            operations += 1
            responses = {str(key) for key in operation["responses"]}
            assert any(key.startswith("2") for key in responses), f"{method} {path}"
            assert "501" in responses, f"{method} {path}"
            folder = operation.get("x-apifox-folder")
            assert isinstance(folder, str) and _APIFOX_FOLDER_PATTERN.match(folder), (
                f"{method} {path}: {folder}"
            )
    assert operations == 32
    assert check_openapi_restful(document) == []


def _write_minimal_openapi(tmp_path: Path, folder: Any = None) -> Path:
    operation: dict[str, Any] = {
        "operationId": "getHealth",
        "tags": ["health"],
        "summary": "Health check",
        "responses": {
            "200": {"description": "ok"},
            "501": {
                "description": "not implemented",
                "content": {
                    "application/json": {
                        "schema": {"$ref": "../common/error-message.schema.json"}
                    }
                },
            },
        },
    }
    if folder is not None:
        operation["x-apifox-folder"] = folder
    document = {
        "openapi": "3.1.0",
        "info": {"title": "Minimal", "version": "1.0.0"},
        "servers": [{"url": "http://localhost:8080"}],
        "components": {"securitySchemes": {"bearerAuth": {"type": "http", "scheme": "bearer"}}},
        "paths": {"/api/health": {"get": operation}},
    }
    http_dir = tmp_path / "http"
    http_dir.mkdir(parents=True, exist_ok=True)
    path = http_dir / "openapi.yaml"
    path.write_text(yaml.safe_dump(document, allow_unicode=True), encoding="utf-8")
    return path


def test_ct17_openapi_apifox_folder_rules(tmp_path: Path) -> None:
    _write_minimal_openapi(tmp_path)
    errors = _check_openapi(tmp_path)
    assert any("missing x-apifox-folder" in error for error in errors)

    _write_minimal_openapi(tmp_path, "platform-java")
    errors = _check_openapi(tmp_path)
    assert any("invalid x-apifox-folder" in error for error in errors)

    _write_minimal_openapi(tmp_path, "Platform-Java/auth")
    errors = _check_openapi(tmp_path)
    assert any("invalid x-apifox-folder" in error for error in errors)

    _write_minimal_openapi(tmp_path, "")
    errors = _check_openapi(tmp_path)
    assert any("missing x-apifox-folder" in error for error in errors)

    _write_minimal_openapi(tmp_path, "platform-java/auth")
    errors = _check_openapi(tmp_path)
    assert not any("x-apifox-folder" in error for error in errors)


def test_ct15_openapi_path_rules() -> None:
    document = _load_openapi()
    mutated = copy.deepcopy(document)
    mutated["paths"]["/api/tasks/{taskId}/abort"] = {
        "delete": copy.deepcopy(mutated["paths"]["/api/tasks/{taskId}"]["delete"])
    }
    errors = check_openapi_restful(mutated)
    assert any("/api/tasks/{taskId}/abort" in error for error in errors)

    mutated = copy.deepcopy(document)
    mutated["paths"]["/api/user"] = copy.deepcopy(
        {"get": mutated["paths"]["/api/teams/{teamId}"]["get"]}
    )
    errors = check_openapi_restful(mutated)
    assert any("/api/user" in error for error in errors)

    mutated = copy.deepcopy(document)
    mutated["paths"]["/api/teams/{teamId}/members/{userId}/roles"] = copy.deepcopy(
        {"get": mutated["paths"]["/api/teams/{teamId}"]["get"]}
    )
    errors = check_openapi_restful(mutated)
    assert any("nesting depth" in error for error in errors)

    mutated = copy.deepcopy(document)
    mutated["paths"]["/api/mcp/custom-action"] = {"post": copy.deepcopy(mutated["paths"]["/api/mcp/llm"]["post"])}
    assert check_openapi_restful(mutated) == []


def test_ct16_openapi_method_and_response_rules() -> None:
    document = _load_openapi()

    mutated = copy.deepcopy(document)
    del mutated["paths"]["/api/teams"]["post"]["responses"]["201"]
    errors = check_openapi_restful(mutated)
    assert any("/api/teams post" in error for error in errors)

    mutated = copy.deepcopy(document)
    del mutated["paths"]["/api/teams"]["post"]["responses"]["201"]["headers"]
    errors = check_openapi_restful(mutated)
    assert any("Location" in error for error in errors)

    mutated = copy.deepcopy(document)
    del mutated["paths"]["/api/teams/{teamId}"]["delete"]["responses"]["204"]
    errors = check_openapi_restful(mutated)
    assert any("delete" in error for error in errors)

    mutated = copy.deepcopy(document)
    mutated["paths"]["/api/teams/{teamId}"]["get"]["requestBody"] = {
        "required": True,
        "content": {"application/json": {"schema": {"type": "object"}}},
    }
    errors = check_openapi_restful(mutated)
    assert any("requestBody" in error for error in errors)

    mutated = copy.deepcopy(document)
    mutated["paths"]["/api/teams/{teamId}"]["get"]["responses"]["404"] = {
        "description": "missing error schema",
        "content": {"application/json": {"schema": {"type": "object"}}},
    }
    errors = check_openapi_restful(mutated)
    assert any("404" in error and "error-message.schema.json" in error for error in errors)


def test_ct18_openapi_problem_contract_rules() -> None:
    document = _load_openapi()

    mutated = copy.deepcopy(document)
    mutated["paths"]["/api/teams/{teamId}"]["patch"]["requestBody"]["content"] = {
        "application/json": {"schema": {"type": "object"}}
    }
    errors = check_openapi_restful(mutated)
    assert any("merge-patch+json" in error for error in errors)

    mutated = copy.deepcopy(document)
    del mutated["paths"]["/api/teams/{teamId}"]["get"]["responses"]["304"]
    errors = check_openapi_restful(mutated)
    assert any("/api/teams/{teamId} get" in error and "304" in error for error in errors)

    mutated = copy.deepcopy(document)
    mutated["paths"]["/api/teams/{teamId}"]["get"]["responses"]["304"] = {
        "description": "missing etag"
    }
    errors = check_openapi_restful(mutated)
    assert any("/api/teams/{teamId} get" in error and "ETag" in error for error in errors)

    mutated = copy.deepcopy(document)
    del mutated["paths"]["/api/teams"]["post"]["responses"]["422"]
    errors = check_openapi_restful(mutated)
    assert any("/api/teams post" in error and "422" in error for error in errors)

    mutated = copy.deepcopy(document)
    mutated["paths"]["/api/teams/{teamId}"]["get"]["responses"]["404"] = {
        "description": "wrong schema",
        "content": {
            "application/json": {
                "schema": {"$ref": "../common/error.schema.json"}
            }
        },
    }
    errors = check_openapi_restful(mutated)
    assert any("404" in error and "error-message.schema.json" in error for error in errors)

    mutated = copy.deepcopy(document)
    mutated["paths"]["/api/mcp/llm"]["post"]["responses"]["400"] = {
        "description": "wrong schema",
        "content": {
            "application/json": {
                "schema": {"$ref": "../common/error-message.schema.json"}
            }
        },
    }
    errors = check_openapi_restful(mutated)
    assert any("/api/mcp/llm post 400" in error and "error.schema.json" in error for error in errors)

    assert check_openapi_restful(document) == []


def test_ct20_openapi_patch_response_rules() -> None:
    document = _load_openapi()

    mutated = copy.deepcopy(document)
    patch = mutated["paths"]["/api/teams/{teamId}"]["patch"]
    del patch["responses"]["204"]
    patch["responses"]["200"] = {
        "description": "team updated",
        "content": {"application/json": {"schema": {"type": "object"}}},
    }
    errors = check_openapi_restful(mutated)
    assert any("/api/teams/{teamId} patch" in error and "204" in error for error in errors)

    mutated = copy.deepcopy(document)
    mutated["paths"]["/api/teams/{teamId}"]["patch"]["responses"]["204"] = {
        "description": "team updated",
        "content": {"application/json": {"schema": {"type": "object"}}},
    }
    errors = check_openapi_restful(mutated)
    assert any("/api/teams/{teamId} patch" in error and "content" in error for error in errors)

    mutated = copy.deepcopy(document)
    mutated["paths"]["/api/teams/{teamId}"]["patch"]["responses"]["204"] = {
        "description": "team updated"
    }
    assert check_openapi_restful(mutated) == []


def test_ct21_openapi_delete_response_rules() -> None:
    document = _load_openapi()
    mutated = copy.deepcopy(document)
    mutated["paths"]["/api/teams/{teamId}"]["delete"]["responses"]["204"] = {
        "description": "team deleted",
        "content": {"application/json": {"schema": {"type": "object"}}},
    }
    errors = check_openapi_restful(mutated)
    assert any("/api/teams/{teamId} delete" in error and "content" in error for error in errors)


def test_ct22_openapi_post_response_body_whitelist() -> None:
    document = _load_openapi()

    mutated = copy.deepcopy(document)
    mutated["paths"]["/api/users"]["post"]["responses"]["201"]["content"] = {
        "application/json": {"schema": {"type": "object"}}
    }
    errors = check_openapi_restful(mutated)
    assert any("/api/users post" in error and "content" in error for error in errors)

    mutated = copy.deepcopy(document)
    mutated["paths"]["/api/sessions"]["post"]["responses"]["201"]["content"] = {
        "application/json": {"schema": {"type": "object"}}
    }
    assert check_openapi_restful(mutated) == []


def test_ct23_openapi_error_media_type_rules() -> None:
    document = _load_openapi()

    mutated = copy.deepcopy(document)
    mutated["paths"]["/api/teams/{teamId}"]["get"]["responses"]["404"] = {
        "description": "wrong media type",
        "content": {
            "application/problem+json": {
                "schema": {"$ref": "../common/error-message.schema.json"}
            }
        },
    }
    errors = check_openapi_restful(mutated)
    assert any("404" in error and "application/json" in error for error in errors)

    mutated = copy.deepcopy(document)
    mutated["paths"]["/api/teams/{teamId}"]["get"]["responses"]["404"] = {
        "description": "right media type",
        "content": {
            "application/json": {
                "schema": {"$ref": "../common/error-message.schema.json"}
            }
        },
    }
    assert check_openapi_restful(mutated) == []


def test_t19_openapi_auth_components_and_responses_rules() -> None:
    document = _load_openapi()
    assert check_openapi_restful(document) == []

    mutated = copy.deepcopy(document)
    mutated["components"]["responses"]["Unauthenticated"]["description"] = "未认证"
    errors = check_openapi_restful(mutated)
    assert any("Unauthenticated" in error and "description" in error for error in errors)

    mutated = copy.deepcopy(document)
    mutated["components"]["responses"]["LoginExpired"]["description"] = "无权限"
    errors = check_openapi_restful(mutated)
    assert any("LoginExpired" in error and "description" in error for error in errors)

    mutated = copy.deepcopy(document)
    del mutated["paths"]["/api/teams"]["get"]["responses"]["403"]
    errors = check_openapi_restful(mutated)
    assert any(
        "/api/teams get" in error and "401 and 403" in error for error in errors
    )

    mutated = copy.deepcopy(document)
    del mutated["paths"]["/api/teams"]["get"]["responses"]["401"]
    errors = check_openapi_restful(mutated)
    assert any(
        "/api/teams get" in error and "401 and 403" in error for error in errors
    )

    mutated = copy.deepcopy(document)
    mutated["paths"]["/api/teams"]["get"]["responses"]["403"] = {
        "$ref": "#/components/responses/Unauthenticated"
    }
    errors = check_openapi_restful(mutated)
    assert any(
        "/api/teams get 403" in error and "LoginExpired" in error for error in errors
    )

    mutated = copy.deepcopy(document)
    mutated["paths"]["/api/sessions"]["post"]["responses"]["401"] = {
        "$ref": "#/components/responses/Unauthenticated"
    }
    errors = check_openapi_restful(mutated)
    assert any(
        "/api/sessions post" in error and "without Authorization" in error
        for error in errors
    )

    mutated = copy.deepcopy(document)
    mutated["paths"]["/api/sessions"]["post"]["responses"]["403"] = {
        "$ref": "#/components/responses/LoginExpired"
    }
    errors = check_openapi_restful(mutated)
    assert any(
        "/api/sessions post" in error and "without Authorization" in error
        for error in errors
    )

    mutated = copy.deepcopy(document)
    del mutated["paths"]["/api/sessions/current"]["patch"]["responses"]["403"]
    errors = check_openapi_restful(mutated)
    assert any(
        "/api/sessions/current patch" in error and "refresh operation" in error
        for error in errors
    )


def test_ct19_protected_operation_requires_authorization_parameter() -> None:
    document = _load_openapi()
    mutated = copy.deepcopy(document)
    parameters = mutated["paths"]["/api/teams"]["get"]["parameters"]
    mutated["paths"]["/api/teams"]["get"]["parameters"] = [
        parameter
        for parameter in parameters
        if parameter.get("$ref") != "#/components/parameters/Authorization"
    ]
    errors = check_openapi_restful(mutated)
    assert any(
        "/api/teams get" in error and "Authorization" in error for error in errors
    )
    assert check_openapi_restful(document) == []


def test_ct11_asyncapi() -> None:
    document = yaml.safe_load((CONTRACTS / "events" / "asyncapi.yaml").read_text(encoding="utf-8"))
    assert document["asyncapi"] == "3.0.0"
    channels = list(document["channels"].values())
    stream = next(channel for channel in channels if channel.get("address") == "events.stream")
    messages = document["components"]["messages"]
    names = set()
    for message_ref in stream["messages"].values():
        key = message_ref["$ref"].rsplit("/", 1)[-1]
        names.add(messages[key]["name"])
    assert names == set(EVENT_TYPES)


def test_ct14_check_contracts_repository() -> None:
    assert check_contracts(CONTRACTS) == []


def _log_validator() -> Draft202012Validator:
    """加载统一日志 schema 校验器。"""
    return _validator(_load_schema("common/log.schema.json"))


def _base_log() -> dict[str, Any]:
    """构造一条满足日志 schema 的基础样例。"""
    return {
        "timestamp": "2026-12-30T10:00:00.000+08:00",
        "level": "INFO",
        "service": "web",
        "message": "hello",
    }


def test_log_ct01_missing_required_fields_fail() -> None:
    validator = _log_validator()
    for field in ("timestamp", "level", "service", "message"):
        sample = _base_log()
        del sample[field]
        errors = list(validator.iter_errors(sample))
        assert errors, field
        assert any(field in list(error.absolute_path) or field in error.message for error in errors)


def test_log_ct02_invalid_timestamp_fail() -> None:
    validator = _log_validator()
    for timestamp in (
        "2026-12-29T21:18:01+08:00",
        "2026-12-29T21:18:01.123Z",
        "2026-12-29T21:18:01.123+00:00",
    ):
        sample = _base_log()
        sample["timestamp"] = timestamp
        assert list(validator.iter_errors(sample)), timestamp


def test_log_ct03_invalid_level_fail() -> None:
    validator = _log_validator()
    assert set(LOG_LEVELS) == {"DEBUG", "INFO", "WARN", "ERROR"}
    for level in ("info", "WARNING", "TRACE"):
        sample = _base_log()
        sample["level"] = level
        assert list(validator.iter_errors(sample)), level


def test_log_ct04_unknown_service_fails() -> None:
    validator = _log_validator()
    assert len(LOG_SERVICES) == 6
    sample = _base_log()
    sample["service"] = "unknown"
    assert list(validator.iter_errors(sample)) != []


def test_log_ct05_trace_and_step_pair_rules() -> None:
    validator = _log_validator()
    invalid_pairs = (
        {"traceId": "t-1"},
        {"step": 1},
        {"traceId": "t-1", "step": 0},
        {"traceId": "t-1", "step": -1},
        {"traceId": "t-1", "step": "1"},
        {"traceId": "t-1", "step": 1.5},
    )
    for pair in invalid_pairs:
        sample = _base_log()
        sample.update(pair)
        assert list(validator.iter_errors(sample)), pair


def test_log_ct06_invalid_error_object_fails() -> None:
    validator = _log_validator()
    invalid_errors: tuple[Any, ...] = (
        "boom",
        {"type": "Error"},
        {"type": "Error", "message": "bad", "stack": 123},
    )
    for error in invalid_errors:
        sample = _base_log()
        sample["level"] = "ERROR"
        sample["error"] = error
        assert list(validator.iter_errors(sample)), error


def test_log_ct07_additional_fields_allowed() -> None:
    validator = _log_validator()
    sample = _base_log()
    sample.update(
        {
            "method": "GET",
            "path": "/health",
            "status": 200,
            "durationMs": 1,
            "containerName": "wcow-web-1",
            "parseError": True,
        }
    )
    assert list(validator.iter_errors(sample)) == []


def test_log_ct08_examples_coverage_enforced(tmp_path: Path) -> None:
    import shutil

    contracts_dir = tmp_path / "contracts"
    shutil.copytree(CONTRACTS, contracts_dir)
    examples_path = contracts_dir / "common" / "examples" / "logs.json"
    samples = json.loads(examples_path.read_text(encoding="utf-8"))
    without_web = [sample for sample in samples if sample.get("service") != "web"]
    examples_path.write_text(json.dumps(without_web), encoding="utf-8")
    errors = _check_logs(contracts_dir)
    assert any("web" in error for error in errors)

    traced_only = [
        sample for sample in samples if "traceId" in sample or "step" in sample
    ]
    examples_path.write_text(json.dumps(traced_only), encoding="utf-8")
    errors = _check_logs(contracts_dir)
    assert any("no-trace" in error for error in errors)


def test_log_invalid_fixtures_fail() -> None:
    validator = _log_validator()
    fixture_names = (
        "bad_log_missing_timestamp.json",
        "bad_log_timestamp_no_millis.json",
        "bad_log_lowercase_level.json",
        "bad_log_trace_without_step.json",
        "bad_log_unknown_service.json",
        "bad_log_error_not_object.json",
    )
    for name in fixture_names:
        sample = json.loads((FIXTURES / name).read_text(encoding="utf-8"))
        assert list(validator.iter_errors(sample)), name
