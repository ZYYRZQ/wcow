"""工具规格数据模型模块。

定义不可变的 ToolSpec 数据类，作为生成文件 ``tools_gen.py`` 的载体类型。
"""

from __future__ import annotations

from dataclasses import dataclass
from typing import Any


@dataclass(frozen=True)
class ToolSpec:
    """单个 MCP 工具的契约规格。

    属性：
        name: 工具名称。
        description: 工具描述文本。
        input_schema: 工具入参 JSON Schema。
        output_schema: 工具出参 JSON Schema。
    """

    name: str
    description: str
    input_schema: dict[str, Any]
    output_schema: dict[str, Any]
