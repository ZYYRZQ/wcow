"""MCP 工具桩实现模块。

为尚未实现的工具提供统一的错误载体，调用时抛出包含 ErrorDto JSON 的 ToolError，
保证契约已冻结而业务逻辑尚未落地时接口行为一致。
"""

from __future__ import annotations

import json
import uuid
from collections.abc import Callable
from typing import Any

from fastmcp.exceptions import ToolError


def error_dto(tool: str) -> dict[str, Any]:
    """构造工具未实现的标准错误载体。

    参数：
        tool: 工具名称，用于拼接错误消息。
    返回：
        符合 ErrorDto 结构的字典：code 为 NOT_IMPLEMENTED，retryable 为 False，
        traceId 为随机 32 位十六进制串，details 为 None。
    """
    return {
        "code": "NOT_IMPLEMENTED",
        "message": f"{tool} is not implemented",
        "traceId": uuid.uuid4().hex,
        "retryable": False,
        "details": None,
    }


def stub_tool(name: str) -> Callable[..., Any]:
    """为指定工具名创建桩函数。

    参数：
        name: 工具名称。
    返回：
        接受任意关键字参数、调用即抛出 ToolError 的函数，函数名已同步为工具名。
    """
    def stub(**kwargs: Any) -> str:
        """桩函数：抛出包含错误载体 JSON 的 ToolError。

        参数：
            **kwargs: 任意工具入参，桩函数不校验也不使用。
        异常：
            ToolError: 始终抛出，消息体为 ErrorDto 的 JSON 字符串。
        """
        raise ToolError(json.dumps(error_dto(name), ensure_ascii=False))

    # 让 FastMCP 与反射工具看到真实的工具名
    stub.__name__ = name
    return stub
