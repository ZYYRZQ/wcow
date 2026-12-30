"""健康检查路由测试。

通过 Starlette 测试客户端请求 ``/healthz``，验证服务存活响应。
"""

from starlette.middleware import Middleware
from starlette.testclient import TestClient

from wcow_mcp_intel.app import build_server
from wcow_mcp_intel.middleware import TraceLogMiddleware


def test_healthz() -> None:
    """验证健康检查接口返回 200、预期 JSON 内容与追踪响应头。"""
    app = build_server().http_app(middleware=[Middleware(TraceLogMiddleware)])
    with TestClient(app) as client:
        response = client.get("/healthz")
    assert response.status_code == 200
    assert response.json() == {"status": "ok", "service": "mcp-intel"}
    assert response.headers["X-Trace-Id"]
    assert response.headers["X-Trace-Step"] == "1"
