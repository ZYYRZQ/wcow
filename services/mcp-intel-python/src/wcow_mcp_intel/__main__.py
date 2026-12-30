"""mcp-intel 服务启动入口。

以 streamable-http 传输方式启动 FastMCP 服务，挂载追踪中间件并监听 0.0.0.0:9102。
"""

import uvicorn
from starlette.middleware import Middleware

from wcow_mcp_intel.app import build_server
from wcow_mcp_intel.logging_setup import configure_logging
from wcow_mcp_intel.middleware import TraceLogMiddleware


def main() -> None:
    """配置日志并构建带追踪中间件的应用后启动 MCP 服务。"""
    configure_logging("mcp-intel")
    app = build_server().http_app(middleware=[Middleware(TraceLogMiddleware)])
    uvicorn.run(app, host="0.0.0.0", port=9102, log_config=None, access_log=False)


if __name__ == "__main__":
    main()
