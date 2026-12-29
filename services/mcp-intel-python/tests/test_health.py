"""健康检查路由测试。

通过 Starlette 测试客户端请求 ``/healthz``，验证服务存活响应。
"""

from starlette.testclient import TestClient

from wcow_mcp_intel.app import build_server


def test_healthz() -> None:
    """验证健康检查接口返回 200 及预期 JSON 内容。"""
    client = TestClient(build_server().http_app())
    response = client.get("/healthz")
    assert response.status_code == 200
    assert response.json() == {"status": "ok", "service": "mcp-intel"}
