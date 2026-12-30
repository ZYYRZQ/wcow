"""健康检查接口测试。

通过 FastAPI 测试客户端请求 ``/health``，验证状态码与响应体。
"""

from fastapi.testclient import TestClient

from wcow_orchestrator.app import create_app


def test_health() -> None:
    """验证健康检查接口返回 200、预期 JSON 内容与追踪响应头。"""
    response = TestClient(create_app()).get("/health")
    assert response.status_code == 200
    assert response.json() == {"status": "ok", "service": "orchestrator"}
    assert response.headers["X-Trace-Id"]
    assert response.headers["X-Trace-Step"] == "1"
