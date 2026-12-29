"""MCP 工具列表与桩工具调用测试。

验证服务暴露的工具集合与契约一致，且桩工具调用返回 NOT_IMPLEMENTED 错误。
"""

import json

from fastmcp import Client

from wcow_mcp_intel.app import build_server


async def test_list_tools() -> None:
    """验证工具列表恰好包含 mcp-intel 的三个契约工具。"""
    server = build_server()
    async with Client(server) as client:
        tools = await client.list_tools()
    assert {tool.name for tool in tools} == {"summarize_code", "rerank", "static_scan"}


async def test_call_stub_tool() -> None:
    """验证调用桩工具返回工具级错误及标准 ErrorDto 载荷。"""
    server = build_server()
    async with Client(server) as client:
        result = await client.call_tool("summarize_code", {"chunks": []}, raise_on_error=False)
    assert result.is_error is True
    payload = json.loads(result.content[0].text)
    assert payload["code"] == "NOT_IMPLEMENTED"
    assert payload["retryable"] is False
    assert payload["traceId"]
