"""orchestrator 日志与追踪中间件测试。

覆盖 JSON 格式化字段、级别归一、异常对象、追踪上下文绑定与请求头回写。
"""

from __future__ import annotations

import json
import logging
import re
from typing import Any

import pytest
from fastapi.testclient import TestClient

from wcow_orchestrator.app import create_app
from wcow_orchestrator.logging_setup import (
    JsonFormatter,
    TraceContext,
    bind_trace,
    configure_logging,
    reset_trace,
)

TIMESTAMP_PATTERN = re.compile(r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}\+08:00$")
UUID_PATTERN = re.compile(r"^[0-9a-f]{32}$")


def _record(
    level: int = logging.INFO, message: str = "hello", exc_info: Any = None
) -> logging.LogRecord:
    """构造测试用标准日志记录。"""
    return logging.LogRecord(
        "wcow_orchestrator.test", level, __file__, 1, message, (), exc_info
    )


def _parse_logs(output: str) -> list[dict[str, Any]]:
    """解析捕获的 JSON 日志行。"""
    lines = [line for line in output.strip().splitlines() if line.strip()]
    assert lines, "expected log output"
    return [json.loads(line) for line in lines]


def test_p01_formatter_outputs_trace_fields() -> None:
    """验证带追踪上下文的 INFO 日志输出完整 JSON 字段。"""
    token = bind_trace(TraceContext("t-py-1", 2))
    try:
        output = JsonFormatter("orchestrator").format(_record())
    finally:
        reset_trace(token)
    payload = json.loads(output)
    assert TIMESTAMP_PATTERN.match(payload["timestamp"])
    assert payload["level"] == "INFO"
    assert payload["service"] == "orchestrator"
    assert "env" not in payload
    assert payload["logger"] == "wcow_orchestrator.test"
    assert payload["message"] == "hello"
    assert payload["traceId"] == "t-py-1"
    assert payload["step"] == 2
    assert isinstance(payload["step"], int)


def test_p02_level_mapping_and_error_object(capsys: pytest.CaptureFixture[str]) -> None:
    """验证无上下文级别归一、异常对象字段与 warnings 输出。"""
    formatter = JsonFormatter("orchestrator")
    warning = json.loads(formatter.format(_record(logging.WARNING, "warn")))
    assert warning["level"] == "WARN"
    assert "traceId" not in warning
    assert "step" not in warning
    critical = json.loads(formatter.format(_record(logging.CRITICAL, "critical")))
    assert critical["level"] == "ERROR"
    try:
        raise RuntimeError("boom")
    except RuntimeError:
        import sys

        error_payload = json.loads(
            formatter.format(_record(logging.ERROR, "failed", sys.exc_info()))
        )
    assert error_payload["level"] == "ERROR"
    error = error_payload["error"]
    assert error["type"] == "RuntimeError"
    assert error["message"] == "boom"
    assert "RuntimeError: boom" in error["stack"]

    configure_logging("orchestrator")
    import warnings

    warnings.warn("warn-text", UserWarning, stacklevel=2)
    logs = _parse_logs(capsys.readouterr().out)
    assert any("warn-text" in str(entry.get("message", "")) for entry in logs)


def test_p03_middleware_echoes_trace_headers(capsys: pytest.CaptureFixture[str]) -> None:
    """验证无头与带追踪头请求的响应头回写与访问日志一致性。"""
    configure_logging("orchestrator")
    client = TestClient(create_app())
    first = client.get("/health")
    assert first.status_code == 200
    assert first.json() == {"status": "ok", "service": "orchestrator"}
    first_trace = first.headers["X-Trace-Id"]
    assert UUID_PATTERN.match(first_trace)
    assert first.headers["X-Trace-Step"] == "1"

    second = client.get("/health", headers={"X-Trace-Id": "t-py-3", "X-Trace-Step": "5"})
    assert second.status_code == 200
    assert second.json() == {"status": "ok", "service": "orchestrator"}
    assert second.headers["X-Trace-Id"] == "t-py-3"
    assert second.headers["X-Trace-Step"] == "5"

    logs = [
        entry
        for entry in _parse_logs(capsys.readouterr().out)
        if str(entry.get("message", "")).startswith("request completed ")
    ]
    assert len(logs) == 2
    assert logs[0]["traceId"] == first_trace
    assert logs[0]["step"] == 1
    assert logs[1]["traceId"] == "t-py-3"
    assert logs[1]["step"] == 5


def test_p04_invalid_step_falls_back_to_one(capsys: pytest.CaptureFixture[str]) -> None:
    """验证非法步骤头归一为 1 且访问日志同步。"""
    configure_logging("orchestrator")
    client = TestClient(create_app())
    for step in ("bad", "0"):
        response = client.get(
            "/health", headers={"X-Trace-Id": "t-py-4", "X-Trace-Step": step}
        )
        assert response.status_code == 200
        assert response.headers["X-Trace-Step"] == "1"
        logs = [
            entry
            for entry in _parse_logs(capsys.readouterr().out)
            if str(entry.get("message", "")).startswith("request completed ")
        ]
        assert logs[-1]["step"] == 1
        assert logs[-1]["traceId"] == "t-py-4"
