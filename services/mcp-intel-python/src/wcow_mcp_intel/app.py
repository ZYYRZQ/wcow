"""mcp-intel 服务应用装配模块。

根据生成契约中的工具定义构建 FastMCP 实例，注册桩工具与健康检查路由。
"""

from __future__ import annotations

from fastmcp import FastMCP
from fastmcp.tools import FunctionTool
from starlette.requests import Request
from starlette.responses import JSONResponse

from wcow_mcp_intel.contract.tools_gen import TOOL_SPECS
from wcow_mcp_intel.stub import stub_tool


def build_server() -> FastMCP:
    """构建并配置 mcp-intel 的 FastMCP 服务实例。

    遍历契约生成的工具规格，将每个工具注册为返回未实现错误的桩函数，
    并挂载 ``/healthz`` 健康检查路由。
    返回：
        配置完成的 FastMCP 实例。
    """
    server = FastMCP("mcp-intel")
    for spec in TOOL_SPECS:
        # 工具入参 schema 直接取自契约生成规格，函数实现统一为桩
        server.add_tool(
            FunctionTool(
                name=spec.name,
                description=spec.description,
                parameters=spec.input_schema,
                fn=stub_tool(spec.name),
            )
        )

    @server.custom_route("/healthz", methods=["GET"])
    async def healthz(request: Request) -> JSONResponse:
        """健康检查路由，返回服务状态与名称。

        参数：
            request: Starlette 请求对象（当前未使用）。
        返回：
            状态码 200、内容为 ``{"status": "ok", "service": "mcp-intel"}`` 的 JSON 响应。
        """
        return JSONResponse({"status": "ok", "service": "mcp-intel"})

    return server
