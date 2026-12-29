"""mcp-intel 服务启动入口。

以 streamable-http 传输方式启动 FastMCP 服务，监听 0.0.0.0:9102。
"""

from wcow_mcp_intel.app import build_server


def main() -> None:
    """构建并启动 MCP 服务。"""
    build_server().run(transport="streamable-http", host="0.0.0.0", port=9102)


if __name__ == "__main__":
    main()
