from __future__ import annotations

import copy
import json
from pathlib import Path
from typing import Any

import yaml
from jsonschema import Draft202012Validator

from wcow_tools.contracts import (
    ERROR_CODES,
    EVENT_TYPES,
    PAYLOAD_SCHEMAS,
    SERVICES,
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
    assert len(samples) == 16
    assert {sample["code"] for sample in samples} == set(ERROR_CODES)
    for sample in samples:
        assert list(_validator(schema).iter_errors(sample)) == []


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
    for path, item in document["paths"].items():
        for method, operation in item.items():
            responses = {str(key) for key in operation["responses"]}
            assert any(key.startswith("2") for key in responses), f"{method} {path}"
            assert "501" in responses, f"{method} {path}"
    assert check_openapi_restful(document) == []


def test_ct15_openapi_path_rules() -> None:
    document = _load_openapi()
    mutated = copy.deepcopy(document)
    mutated["paths"]["/api/v1/tasks/{taskId}/abort"] = {
        "delete": copy.deepcopy(mutated["paths"]["/api/v1/tasks/{taskId}"]["delete"])
    }
    errors = check_openapi_restful(mutated)
    assert any("/api/v1/tasks/{taskId}/abort" in error for error in errors)

    mutated = copy.deepcopy(document)
    mutated["paths"]["/api/v1/user"] = copy.deepcopy(
        {"get": mutated["paths"]["/api/v1/teams/{teamId}"]["get"]}
    )
    errors = check_openapi_restful(mutated)
    assert any("/api/v1/user" in error for error in errors)

    mutated = copy.deepcopy(document)
    mutated["paths"]["/api/v1/teams/{teamId}/members/{userId}/roles"] = copy.deepcopy(
        {"get": mutated["paths"]["/api/v1/teams/{teamId}"]["get"]}
    )
    errors = check_openapi_restful(mutated)
    assert any("nesting depth" in error for error in errors)

    mutated = copy.deepcopy(document)
    mutated["paths"]["/mcp/custom-action"] = {"post": copy.deepcopy(mutated["paths"]["/mcp/llm"]["post"])}
    assert check_openapi_restful(mutated) == []


def test_ct16_openapi_method_and_response_rules() -> None:
    document = _load_openapi()

    mutated = copy.deepcopy(document)
    del mutated["paths"]["/api/v1/teams"]["post"]["responses"]["201"]
    errors = check_openapi_restful(mutated)
    assert any("/api/v1/teams post" in error for error in errors)

    mutated = copy.deepcopy(document)
    del mutated["paths"]["/api/v1/teams"]["post"]["responses"]["201"]["headers"]
    errors = check_openapi_restful(mutated)
    assert any("Location" in error for error in errors)

    mutated = copy.deepcopy(document)
    del mutated["paths"]["/api/v1/teams/{teamId}"]["delete"]["responses"]["204"]
    errors = check_openapi_restful(mutated)
    assert any("delete" in error for error in errors)

    mutated = copy.deepcopy(document)
    mutated["paths"]["/api/v1/teams/{teamId}"]["get"]["requestBody"] = {
        "required": True,
        "content": {"application/json": {"schema": {"type": "object"}}},
    }
    errors = check_openapi_restful(mutated)
    assert any("requestBody" in error for error in errors)

    mutated = copy.deepcopy(document)
    mutated["paths"]["/api/v1/teams/{teamId}"]["get"]["responses"]["404"] = {
        "description": "missing error schema",
        "content": {"application/json": {"schema": {"type": "object"}}},
    }
    errors = check_openapi_restful(mutated)
    assert any("404" in error and "error.schema.json" in error for error in errors)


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
