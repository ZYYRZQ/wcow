from __future__ import annotations

import copy
from pathlib import Path
from typing import Any

import pytest
import yaml

from wcow_tools import apifox
from wcow_tools.cli import main


def _write_openapi(
    root: Path,
    paths: dict[str, Any],
    components: dict[str, Any] | None = None,
) -> Path:
    """在临时仓库目录写入本地 OpenAPI 契约。"""
    document: dict[str, Any] = {"openapi": "3.1.0", "paths": paths}
    if components is not None:
        document["components"] = components
    spec = root / "contracts" / "http" / "openapi.yaml"
    spec.parent.mkdir(parents=True, exist_ok=True)
    spec.write_text(yaml.safe_dump(document), encoding="utf-8")
    return spec


def _set_credentials(monkeypatch: pytest.MonkeyPatch) -> None:
    """注入 Apifox 访问配置，避免测试读取真实密钥文件。"""
    monkeypatch.setenv("APIFOX_ACCESS_TOKEN", "test-token")
    monkeypatch.setenv("APIFOX_PROJECT_ID", "9192505")
    monkeypatch.delenv("APIFOX_BASE_URL", raising=False)
    monkeypatch.delenv("WCOW_REPO_ROOT", raising=False)


def _fake_export(remote_document: dict[str, Any]):
    """构造替换 ``_request`` 的导出接口桩函数。"""

    def fake(
        config: apifox.ApifoxConfig,
        method: str,
        path: str,
        body: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        return {"data": remote_document}

    return fake


def _operation(
    summary: str,
    *,
    parameters: list[dict[str, Any]] | None = None,
    request_body: dict[str, Any] | None = None,
    folder: str | None = None,
) -> dict[str, Any]:
    """构造本地 OpenAPI 操作定义。"""
    operation: dict[str, Any] = {"summary": summary, "tags": [], "responses": {}}
    if parameters is not None:
        operation["parameters"] = parameters
    if request_body is not None:
        operation["requestBody"] = request_body
    if folder is not None:
        operation["x-apifox-folder"] = folder
    return operation


def _auth_parameter() -> dict[str, Any]:
    """构造 Authorization 请求头参数。"""
    return {
        "name": "Authorization",
        "in": "header",
        "required": True,
        "description": "访问令牌",
        "example": "Bearer {{accessToken}}",
        "schema": {"type": "string"},
    }


class _FakeBackend:
    """模拟 Apifox 接口与脚本库存储的测试后端。"""

    def __init__(
        self,
        items: list[dict[str, Any]],
        library: list[dict[str, Any]] | None = None,
        *,
        remote_document: dict[str, Any] | None = None,
    ) -> None:
        self.items = copy.deepcopy(items)
        self.library = copy.deepcopy(library or [])
        self.remote_document = remote_document
        self.calls: list[tuple[str, str, Any]] = []
        self._next_item_id = 1000
        self._next_library_id = 500

    def request(
        self,
        config: apifox.ApifoxConfig,
        method: str,
        path: str,
        body: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        self.calls.append((method, path, copy.deepcopy(body)))
        if method == "GET" and "/http-apis?" in path:
            if "page=1&" in path:
                return {"data": copy.deepcopy(self.items)}
            return {"data": []}
        if method == "GET" and path.endswith("/api-case-scripts"):
            return {"data": copy.deepcopy(self.library)}
        if method == "POST" and path.endswith("/api-case-scripts"):
            payload = body or {}
            entry = {"id": self._next_library_id, **payload}
            self._next_library_id += 1
            self.library.append(entry)
            return {"data": copy.deepcopy(entry)}
        if method == "PUT" and "/api-case-scripts/" in path:
            entry_id = int(path.rsplit("/", 1)[-1])
            payload = body or {}
            for index, entry in enumerate(self.library):
                if entry.get("id") == entry_id:
                    updated = {**entry, **payload, "id": entry_id}
                    self.library[index] = updated
                    return {"data": None}
            return {"success": False}
        if method == "POST" and path.endswith("/http-apis"):
            payload = body or {}
            item = {"id": self._next_item_id, **payload}
            self._next_item_id += 1
            self.items.append(item)
            return {"data": copy.deepcopy(item)}
        if method == "PUT" and "/http-apis/" in path:
            item_id = int(path.rsplit("/", 1)[-1])
            payload = body or {}
            for index, item in enumerate(self.items):
                if item.get("id") == item_id:
                    self.items[index] = copy.deepcopy(payload)
                    return {"success": True}
            return {"success": False}
        if "export-openapi" in path:
            document = self.remote_document or {"openapi": "3.1.0", "paths": {}}
            return {"data": copy.deepcopy(document)}
        if "api-detail-folders" in path:
            return {"data": []}
        raise AssertionError(f"unexpected request {method} {path}")

    def http_api_updates(self) -> list[tuple[str, dict[str, Any]]]:
        """返回全部接口更新与创建请求。"""
        return [
            (path, body)
            for method, path, body in self.calls
            if method in {"POST", "PUT"} and "/http-apis" in path
        ]

    def library_mutations(self) -> list[tuple[str, str, Any]]:
        """返回全部脚本库写入请求。"""
        return [
            (method, path, body)
            for method, path, body in self.calls
            if method in {"POST", "PUT", "DELETE"} and "api-case-scripts" in path
        ]


def _remote_item(
    item_id: int,
    method: str,
    path: str,
    name: str,
    *,
    headers: list[dict[str, Any]] | None = None,
    extra: dict[str, Any] | None = None,
) -> dict[str, Any]:
    """构造远端接口定义对象。"""
    item: dict[str, Any] = {
        "id": item_id,
        "method": method,
        "path": path,
        "name": name,
        "description": "",
        "tags": [],
        "parameters": {
            "path": [],
            "query": [],
            "header": headers or [],
            "cookie": [],
        },
        "responses": [],
        "preProcessors": [],
        "postProcessors": [],
    }
    if extra:
        item.update(extra)
    return item


def test_c1_missing_local_endpoint_detected(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
    capsys: pytest.CaptureFixture[str],
) -> None:
    _set_credentials(monkeypatch)
    _write_openapi(
        tmp_path,
        {
            "/api/alpha": {"get": {"summary": "Alpha"}},
            "/api/beta": {"post": {"summary": "Beta"}},
        },
    )
    remote = {"paths": {"/api/alpha": {"get": {"summary": "Alpha"}}}}
    monkeypatch.setattr(apifox, "_request", _fake_export(remote))
    monkeypatch.chdir(tmp_path)
    diff = apifox.check_sync(tmp_path)
    assert diff.missing == [("POST", "/api/beta")]
    assert diff.extra == []
    assert diff.changed == []
    assert main(["apifox", "check"]) == 1
    output = capsys.readouterr().out
    assert '"missing"' in output
    assert "/api/beta" in output


def test_c2_ignored_endpoint_not_reported_extra(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    _set_credentials(monkeypatch)
    _write_openapi(tmp_path, {"/api/alpha": {"get": {"summary": "Alpha"}}})
    remote = {
        "paths": {
            "/api/alpha": {"get": {"summary": "Alpha"}},
            "/api/mcp/mcp-code": {"post": {"summary": "mcp-code"}},
            "/api/removed": {"get": {"summary": "Removed"}},
        }
    }
    monkeypatch.setattr(apifox, "_request", _fake_export(remote))
    diff = apifox.check_sync(tmp_path)
    assert ("POST", "/api/mcp/mcp-code") not in diff.extra
    assert diff.extra == [("GET", "/api/removed")]


def test_c3_changed_summary_detected(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    _set_credentials(monkeypatch)
    _write_openapi(tmp_path, {"/api/alpha": {"get": {"summary": "Local"}}})
    remote = {"paths": {"/api/alpha": {"get": {"summary": "Remote"}}}}
    monkeypatch.setattr(apifox, "_request", _fake_export(remote))
    diff = apifox.check_sync(tmp_path)
    assert diff.changed == [("GET", "/api/alpha")]
    assert diff.missing == []
    assert diff.extra == []


def test_c4_identical_spec_exits_zero(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    _set_credentials(monkeypatch)
    _write_openapi(tmp_path, {"/api/alpha": {"get": {"summary": "Alpha"}}})
    remote = {"paths": {"/api/alpha": {"get": {"summary": "Alpha"}}}}
    monkeypatch.setattr(apifox, "_request", _fake_export(remote))
    monkeypatch.chdir(tmp_path)
    diff = apifox.check_sync(tmp_path)
    assert diff.missing == []
    assert diff.extra == []
    assert diff.changed == []
    assert main(["apifox", "check"]) == 0


def test_c5_export_empty_response_retries_then_fails(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    calls: list[int] = []
    sleeps: list[float] = []

    def fake(
        config: apifox.ApifoxConfig,
        method: str,
        path: str,
        body: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        calls.append(1)
        return {}

    monkeypatch.setattr(apifox, "_request", fake)
    monkeypatch.setattr(apifox.time, "sleep", lambda seconds: sleeps.append(seconds))
    config = apifox.ApifoxConfig(token="t", project_id="p", base_url="http://127.0.0.1")
    with pytest.raises(apifox.ApifoxError):
        apifox.export_openapi(config)
    assert len(calls) == 3
    assert sleeps == [2, 2]


def test_c6_missing_spec_raises(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    _set_credentials(monkeypatch)
    with pytest.raises(apifox.ApifoxError) as exc_info:
        apifox.check_sync(tmp_path)
    assert "openapi.yaml" in str(exc_info.value)


def test_c7_empty_paths_raises(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    _set_credentials(monkeypatch)
    _write_openapi(tmp_path, {})
    with pytest.raises(apifox.ApifoxError) as exc_info:
        apifox.check_sync(tmp_path)
    assert "paths" in str(exc_info.value)


def test_c9_sync_configures_endpoint_scripts_and_content_type(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    _set_credentials(monkeypatch)
    merge_body = {
        "required": True,
        "content": {
            "application/merge-patch+json": {
                "schema": {"type": "object"}
            }
        },
    }
    _write_openapi(
        tmp_path,
        {
            "/api/sessions": {"post": _operation("Login")},
            "/api/sessions/current": {"patch": _operation("Refresh")},
            "/api/teams": {"get": _operation("List teams", parameters=[_auth_parameter()])},
            "/api/teams/{teamId}": {
                "patch": _operation(
                    "Update a team",
                    parameters=[_auth_parameter()],
                    request_body=merge_body,
                )
            },
        },
    )
    backend = _FakeBackend(
        [
            _remote_item(1, "POST", "/api/sessions", "Login"),
            _remote_item(2, "PATCH", "/api/sessions/current", "Refresh"),
            _remote_item(
                3,
                "GET",
                "/api/teams",
                "List teams",
                headers=[_auth_parameter()],
            ),
            _remote_item(
                4,
                "PATCH",
                "/api/teams/{teamId}",
                "Update a team",
                headers=[_auth_parameter()],
                extra={
                    "requestBody": {"type": "application/json", "mediaType": ""},
                    "responses": [],
                },
            ),
        ]
    )
    monkeypatch.setattr(apifox, "_request", backend.request)
    monkeypatch.chdir(tmp_path)
    assert main(["apifox", "sync"]) == 0
    updates = backend.http_api_updates()
    assert len(updates) == 4
    by_path = {path: body for path, body in updates}
    library_by_name = {entry["name"]: entry for entry in backend.library}
    login = by_path["/api/v1/projects/9192505/http-apis/1"]
    assert login["postProcessors"][0]["type"] == "commonScript"
    assert login["postProcessors"][0]["data"] == [
        library_by_name[apifox.SESSION_EXTRACT_LIBRARY]["id"]
    ]
    assert "pm.response" not in str(login["postProcessors"][0])
    refresh = by_path["/api/v1/projects/9192505/http-apis/2"]
    assert refresh["postProcessors"][0]["data"] == [
        library_by_name[apifox.SESSION_EXTRACT_LIBRARY]["id"]
    ]
    teams = by_path["/api/v1/projects/9192505/http-apis/3"]
    assert teams["postProcessors"][0]["data"] == [
        library_by_name[apifox.TOKEN_REFRESH_LIBRARY]["id"]
    ]
    update_team = by_path["/api/v1/projects/9192505/http-apis/4"]
    content_type_headers = [
        header
        for header in update_team["parameters"]["header"]
        if header["name"] == "Content-Type"
    ]
    assert content_type_headers[0]["example"] == "application/merge-patch+json"
    assert update_team["requestBody"]["type"] == "raw"
    assert update_team["requestBody"]["mediaType"] == "application/merge-patch+json"
    assert update_team["preProcessors"][0]["type"] == "customScript"
    assert "application/merge-patch+json" in update_team["preProcessors"][0]["data"]
    library_names = {entry["name"] for entry in backend.library}
    assert library_names == {
        apifox.SESSION_EXTRACT_LIBRARY,
        apifox.TOKEN_REFRESH_LIBRARY,
    }


def test_c8_sync_runs_check_and_keeps_zero_exit(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
    capsys: pytest.CaptureFixture[str],
) -> None:
    _set_credentials(monkeypatch)
    _write_openapi(tmp_path, {"/api/alpha": {"get": _operation("Alpha")}})
    backend = _FakeBackend(
        [],
        remote_document={
            "openapi": "3.1.0",
            "paths": {"/api/alpha": {"get": {"summary": "Remote"}}},
        },
    )
    monkeypatch.setattr(apifox, "_request", backend.request)
    monkeypatch.chdir(tmp_path)
    assert main(["apifox", "sync"]) == 0
    output = capsys.readouterr().out
    assert '"endpointCreated": 1' in output
    assert '"changed"' in output
    assert "/api/alpha" in output
    created = backend.http_api_updates()
    assert len(created) == 1
    assert created[0][0] == "/api/v1/projects/9192505/http-apis"


def test_t21_token_refresh_script_checks_401_and_403() -> None:
    assert set(apifox.SCRIPT_LIBRARY_SCRIPTS) == {
        "wcow-token-extract",
        "wcow-token-refresh",
        "wcow-content-type-form",
        "wcow-content-type-merge-patch",
    }
    assert "pm.response.code == 401" in apifox.TOKEN_REFRESH_SCRIPT
    assert "pm.response.code == 403" in apifox.TOKEN_REFRESH_SCRIPT
    assert "UNAUTHENTICATED" not in apifox.TOKEN_REFRESH_SCRIPT
    assert (
        apifox.SCRIPT_LIBRARY_SCRIPTS["wcow-token-refresh"]
        == apifox.TOKEN_REFRESH_SCRIPT
    )


def test_t22_sync_only_updates_missing_post_script(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    _set_credentials(monkeypatch)
    _write_openapi(
        tmp_path,
        {
            "/api/alpha": {"get": _operation("Alpha")},
            "/api/teams": {
                "get": _operation("List teams", parameters=[_auth_parameter()])
            },
        },
    )
    teams_item = _remote_item(
        3,
        "GET",
        "/api/teams",
        "List teams",
        headers=[_auth_parameter()],
        extra={
            "description": "remote description",
            "tags": ["keep"],
            "responses": [{"code": 200, "description": "ok"}],
            "requestBody": {"type": "application/json", "mediaType": "application/json"},
            "preProcessors": [
                apifox._script_item("console.log('custom');", "prerequest")
            ],
        },
    )
    backend = _FakeBackend(
        [_remote_item(1, "GET", "/api/alpha", "Alpha"), teams_item]
    )
    monkeypatch.setattr(apifox, "_request", backend.request)
    result = apifox.sync_openapi(tmp_path)
    counters = result["counters"]
    assert counters["endpointUpdated"] == 1
    assert counters["endpointSkipped"] == 1
    assert counters["endpointCreated"] == 0
    assert counters["scriptLibraryUpdated"] == 0
    updates = backend.http_api_updates()
    assert len(updates) == 1
    path, payload = updates[0]
    assert path == "/api/v1/projects/9192505/http-apis/3"
    assert payload["postProcessors"][-1] == apifox._script_item(
        apifox.TOKEN_REFRESH_SCRIPT, "postresponse"
    )
    assert payload["preProcessors"] == teams_item["preProcessors"]
    assert payload["name"] == teams_item["name"]
    assert payload["description"] == teams_item["description"]
    assert payload["parameters"] == teams_item["parameters"]
    assert payload["requestBody"] == teams_item["requestBody"]
    assert payload["responses"] == teams_item["responses"]
    assert payload["tags"] == teams_item["tags"]
    assert backend.library_mutations() == []


def test_t23_identical_post_script_skips_put(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    _set_credentials(monkeypatch)
    _write_openapi(
        tmp_path,
        {
            "/api/teams": {
                "get": _operation("List teams", parameters=[_auth_parameter()])
            }
        },
    )
    remote = _remote_item(
        3,
        "GET",
        "/api/teams",
        "List teams",
        headers=[_auth_parameter()],
        extra={
            "postProcessors": [
                apifox._script_item(apifox.TOKEN_REFRESH_SCRIPT, "postresponse")
            ]
        },
    )
    backend = _FakeBackend([remote])
    monkeypatch.setattr(apifox, "_request", backend.request)
    result = apifox.sync_openapi(tmp_path)
    counters = result["counters"]
    assert counters["endpointSkipped"] == 1
    assert counters["endpointUpdated"] == 0
    assert backend.http_api_updates() == []
    assert backend.library_mutations() == []


def test_t24_shared_scripts_use_script_library(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    _set_credentials(monkeypatch)
    _write_openapi(
        tmp_path,
        {
            "/api/sessions": {"post": _operation("Login")},
            "/api/sessions/current": {"patch": _operation("Refresh")},
            "/api/teams": {
                "get": _operation("List teams", parameters=[_auth_parameter()])
            },
            "/api/projects": {
                "get": _operation("List projects", parameters=[_auth_parameter()])
            },
        },
    )
    backend = _FakeBackend(
        [
            _remote_item(1, "POST", "/api/sessions", "Login"),
            _remote_item(2, "PATCH", "/api/sessions/current", "Refresh"),
            _remote_item(
                3, "GET", "/api/teams", "List teams", headers=[_auth_parameter()]
            ),
            _remote_item(
                4, "GET", "/api/projects", "List projects", headers=[_auth_parameter()]
            ),
        ]
    )
    monkeypatch.setattr(apifox, "_request", backend.request)
    first = apifox.sync_openapi(tmp_path)
    assert first["counters"]["scriptLibraryUpdated"] == 2
    assert first["counters"]["endpointUpdated"] == 4
    library_by_name = {entry["name"]: entry for entry in backend.library}
    assert set(library_by_name) == {
        apifox.SESSION_EXTRACT_LIBRARY,
        apifox.TOKEN_REFRESH_LIBRARY,
    }
    updates = backend.http_api_updates()
    assert len(updates) == 4
    for _, payload in updates:
        processor = payload["postProcessors"][0]
        assert processor["type"] == "commonScript"
        expected_name = (
            apifox.SESSION_EXTRACT_LIBRARY
            if payload["path"].startswith("/api/sessions")
            else apifox.TOKEN_REFRESH_LIBRARY
        )
        assert processor["data"] == [library_by_name[expected_name]["id"]]
        assert "pm." not in str(processor)

    mutations_after_first = len(backend.library_mutations())
    second = apifox.sync_openapi(tmp_path)
    assert second["counters"]["scriptLibraryUpdated"] == 0
    assert second["counters"]["endpointUpdated"] == 0
    assert second["counters"]["endpointSkipped"] == 4
    assert len(backend.library_mutations()) == mutations_after_first


def test_t25_single_endpoint_script_inline_and_unused_library_untouched(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    _set_credentials(monkeypatch)
    _write_openapi(
        tmp_path,
        {
            "/api/sessions": {"post": _operation("Login")},
            "/api/teams": {"get": _operation("List teams")},
        },
    )
    original_library = [
        {
            "id": 10,
            "name": apifox.SESSION_EXTRACT_LIBRARY,
            "content": "old extract",
        },
        {
            "id": 11,
            "name": apifox.TOKEN_REFRESH_LIBRARY,
            "content": apifox.TOKEN_REFRESH_SCRIPT,
        },
        {
            "id": 12,
            "name": apifox.CONTENT_TYPE_FORM_LIBRARY,
            "content": apifox.CONTENT_TYPE_FORM_SCRIPT,
        },
        {
            "id": 13,
            "name": apifox.CONTENT_TYPE_MERGE_PATCH_LIBRARY,
            "content": apifox.CONTENT_TYPE_MERGE_PATCH_SCRIPT,
        },
    ]
    backend = _FakeBackend(
        [
            _remote_item(1, "POST", "/api/sessions", "Login"),
            _remote_item(2, "GET", "/api/teams", "List teams"),
        ],
        original_library,
    )
    monkeypatch.setattr(apifox, "_request", backend.request)
    result = apifox.sync_openapi(tmp_path)
    counters = result["counters"]
    assert counters["endpointUpdated"] == 1
    assert counters["endpointSkipped"] == 1
    assert counters["scriptLibraryUpdated"] == 0
    updates = backend.http_api_updates()
    assert len(updates) == 1
    payload = updates[0][1]
    processor = payload["postProcessors"][0]
    assert processor["type"] == "customScript"
    assert processor["data"] == apifox.SESSION_EXTRACT_SCRIPT
    assert backend.library == original_library
    assert backend.library_mutations() == []
