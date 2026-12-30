from __future__ import annotations

import inspect
from pathlib import Path

import pytest

from wcow_tools import smoke
from wcow_tools.cli import main

REPO_ROOT = Path(__file__).resolve().parents[3]


def test_cli_check_contracts(monkeypatch) -> None:
    monkeypatch.delenv("WCOW_REPO_ROOT", raising=False)
    monkeypatch.delenv("WCOW_CONTRACTS_DIR", raising=False)
    monkeypatch.chdir(REPO_ROOT)
    assert main(["check-contracts"]) == 0


def test_cli_generate_stubs_check(monkeypatch) -> None:
    monkeypatch.delenv("WCOW_REPO_ROOT", raising=False)
    monkeypatch.delenv("WCOW_CONTRACTS_DIR", raising=False)
    monkeypatch.chdir(REPO_ROOT)
    assert main(["generate-stubs", "--check"]) == 0


def test_smoke_signatures() -> None:
    mcp_post = inspect.signature(smoke.mcp_post)
    assert list(mcp_post.parameters) == [
        "base_url",
        "service",
        "payload",
        "session_id",
        "protocol_version",
    ]
    run = inspect.signature(smoke.run)
    assert list(run.parameters) == ["gateway_url", "platform_url", "web_url"]


def test_initialize_rejects_unexpected_protocol_version(monkeypatch) -> None:
    def fake_mcp_post(
        base_url: str,
        service: str,
        payload: dict[str, object],
        session_id: str | None,
        protocol_version: str | None = None,
    ) -> tuple[dict[str, object], str | None]:
        return {"result": {"protocolVersion": "2025-06-18"}}, "s1"

    monkeypatch.setattr(smoke, "mcp_post", fake_mcp_post)
    with pytest.raises(RuntimeError) as exc_info:
        smoke._initialize("http://gateway", "mcp-code")
    assert "unexpected protocolVersion" in str(exc_info.value)
