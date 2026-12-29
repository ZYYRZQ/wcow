from __future__ import annotations

import inspect
from pathlib import Path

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
    assert list(mcp_post.parameters) == ["base_url", "service", "payload", "session_id"]
    run = inspect.signature(smoke.run)
    assert list(run.parameters) == ["gateway_url", "platform_url", "web_url"]
