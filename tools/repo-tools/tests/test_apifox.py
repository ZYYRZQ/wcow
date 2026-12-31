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
            "/api/v1/alpha": {"get": {"summary": "Alpha"}},
            "/api/v1/beta": {"post": {"summary": "Beta"}},
        },
    )
    remote = {"paths": {"/api/v1/alpha": {"get": {"summary": "Alpha"}}}}
    monkeypatch.setattr(apifox, "_request", _fake_export(remote))
    monkeypatch.chdir(tmp_path)
    diff = apifox.check_sync(tmp_path)
    assert diff.missing == [("POST", "/api/v1/beta")]
    assert diff.extra == []
    assert diff.changed == []
    assert main(["apifox", "check"]) == 1
    output = capsys.readouterr().out
    assert '"missing"' in output
    assert "/api/v1/beta" in output


def test_c2_ignored_endpoint_not_reported_extra(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    _set_credentials(monkeypatch)
    _write_openapi(tmp_path, {"/api/v1/alpha": {"get": {"summary": "Alpha"}}})
    remote = {
        "paths": {
            "/api/v1/alpha": {"get": {"summary": "Alpha"}},
            "/mcp/mcp-code": {"post": {"summary": "mcp-code"}},
            "/api/v1/removed": {"get": {"summary": "Removed"}},
        }
    }
    monkeypatch.setattr(apifox, "_request", _fake_export(remote))
    diff = apifox.check_sync(tmp_path)
    assert ("POST", "/mcp/mcp-code") not in diff.extra
    assert diff.extra == [("GET", "/api/v1/removed")]


def test_c3_changed_summary_detected(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    _set_credentials(monkeypatch)
    _write_openapi(tmp_path, {"/api/v1/alpha": {"get": {"summary": "Local"}}})
    remote = {"paths": {"/api/v1/alpha": {"get": {"summary": "Remote"}}}}
    monkeypatch.setattr(apifox, "_request", _fake_export(remote))
    diff = apifox.check_sync(tmp_path)
    assert diff.changed == [("GET", "/api/v1/alpha")]
    assert diff.missing == []
    assert diff.extra == []


def test_c4_identical_spec_exits_zero(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    _set_credentials(monkeypatch)
    _write_openapi(tmp_path, {"/api/v1/alpha": {"get": {"summary": "Alpha"}}})
    remote = {"paths": {"/api/v1/alpha": {"get": {"summary": "Alpha"}}}}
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


def test_c8_sync_runs_check_and_keeps_zero_exit(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
    capsys: pytest.CaptureFixture[str],
) -> None:
    _set_credentials(monkeypatch)
    _write_openapi(tmp_path, {"/api/v1/alpha": {"get": {"summary": "Alpha"}}})
    remote = {"paths": {"/api/v1/alpha": {"get": {"summary": "Remote"}}}}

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
    assert "/api/v1/alpha" in output
