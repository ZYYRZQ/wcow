from __future__ import annotations

from pathlib import Path
from typing import Any

import pytest
import yaml

from wcow_tools import apifox
from wcow_tools.cli import main


def _write_openapi(root: Path, paths: dict[str, Any]) -> Path:
    """在临时仓库目录写入本地 OpenAPI 契约。"""
    spec = root / "contracts" / "http" / "openapi.yaml"
    spec.parent.mkdir(parents=True, exist_ok=True)
    spec.write_text(yaml.safe_dump({"openapi": "3.1.0", "paths": paths}), encoding="utf-8")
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


def test_c9_sync_configures_endpoint_post_scripts(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    _set_credentials(monkeypatch)
    _write_openapi(
        tmp_path,
        {
            "/api/alpha": {"get": {"summary": "Alpha"}},
            "/api/teams/{teamId}": {
                "patch": {
                    "summary": "Update a team",
                    "requestBody": {
                        "content": {
                            "application/merge-patch+json": {
                                "schema": {"$ref": "#/components/schemas/TeamUpdate"}
                            }
                        }
                    },
                }
            },
        },
    )
    remote = {"paths": {"/api/alpha": {"get": {"summary": "Alpha"}}}}
    items = [
        {
            "id": 1,
            "method": "post",
            "path": "/api/sessions",
            "name": "Login",
            "parameters": {"header": []},
        },
        {
            "id": 2,
            "method": "patch",
            "path": "/api/sessions/current",
            "name": "Refresh",
            "parameters": {"header": []},
        },
        {
            "id": 3,
            "method": "get",
            "path": "/api/teams",
            "name": "List teams",
            "parameters": {"header": [{"name": "Authorization"}]},
        },
        {
            "id": 4,
            "method": "get",
            "path": "/api/health",
            "name": "Health",
            "parameters": {"header": []},
        },
        {
            "id": 5,
            "method": "patch",
            "path": "/api/teams/{teamId}",
            "name": "Update a team",
            "requestBody": {"type": "application/json", "mediaType": ""},
            "parameters": {"header": [{"name": "Authorization"}]},
        },
    ]
    updates: list[tuple[str, dict[str, Any]]] = []

    def fake(
        config: apifox.ApifoxConfig,
        method: str,
        path: str,
        body: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        if "import-openapi" in path:
            return {"data": {"counters": {"endpointUpdated": 1}}}
        if "/http-apis?" in path:
            return {"data": items if "page=1" in path else []}
        if method == "PUT":
            updates.append((path, body or {}))
            return {"success": True}
        return {"data": remote}

    monkeypatch.setattr(apifox, "_request", fake)
    monkeypatch.chdir(tmp_path)
    assert main(["apifox", "sync"]) == 0
    assert len(updates) == 4
    by_path = dict(updates)
    login = by_path["/api/v1/projects/9192505/http-apis/1"]
    assert login["postProcessors"][0]["data"] == apifox.SESSION_EXTRACT_SCRIPT
    refresh = by_path["/api/v1/projects/9192505/http-apis/2"]
    assert refresh["postProcessors"][0]["data"] == apifox.SESSION_EXTRACT_SCRIPT
    teams = by_path["/api/v1/projects/9192505/http-apis/3"]
    assert teams["postProcessors"][0]["data"] == apifox.TOKEN_REFRESH_SCRIPT
    update_team = by_path["/api/v1/projects/9192505/http-apis/5"]
    content_type_headers = [
        header
        for header in update_team["parameters"]["header"]
        if header["name"] == "Content-Type"
    ]
    assert content_type_headers[0]["example"] == "application/merge-patch+json"
    assert update_team["requestBody"]["mediaType"] == "application/merge-patch+json"


def test_c8_sync_runs_check_and_keeps_zero_exit(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
    capsys: pytest.CaptureFixture[str],
) -> None:
    _set_credentials(monkeypatch)
    _write_openapi(tmp_path, {"/api/alpha": {"get": {"summary": "Alpha"}}})
    remote = {"paths": {"/api/alpha": {"get": {"summary": "Remote"}}}}

    def fake(
        config: apifox.ApifoxConfig,
        method: str,
        path: str,
        body: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        if "import-openapi" in path:
            return {"data": {"counters": {"endpointCreated": 1}}}
        return {"data": remote}

    monkeypatch.setattr(apifox, "_request", fake)
    monkeypatch.chdir(tmp_path)
    assert main(["apifox", "sync"]) == 0
    output = capsys.readouterr().out
    assert '"endpointCreated": 1' in output
    assert '"changed"' in output
    assert "/api/alpha" in output
