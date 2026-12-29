"""契约一致性测试。

校验生成文件 ``tools_gen.py`` 中的工具规格与 ``contracts/mcp/tools`` 下
mcp-intel 服务的工具契约逐项一致。
"""

import json
import os
from pathlib import Path

from wcow_mcp_intel.contract.tools_gen import TOOL_SPECS


def _contracts_dir() -> Path:
    """定位仓库契约根目录。

    优先使用环境变量 ``WCOW_CONTRACTS_DIR``；否则依次尝试相对当前文件的路径、
    相对工作目录的路径，并向上遍历父目录查找包含 ``mcp/tools`` 的 contracts 目录。
    返回：
        契约根目录的绝对路径。
    异常：
        FileNotFoundError: 所有候选路径均不存在时抛出。
    """
    override = os.environ.get("WCOW_CONTRACTS_DIR")
    if override:
        return Path(override)
    candidates = [
        Path(__file__).resolve().parent / "../../../contracts",
        Path.cwd() / "contracts",
        Path.cwd() / "../../../contracts",
    ]
    for candidate in candidates:
        if (candidate / "mcp" / "tools").is_dir():
            return candidate.resolve()
    current = Path(__file__).resolve().parent
    for parent in [current, *current.parents]:
        candidate = parent / "contracts"
        if (candidate / "mcp" / "tools").is_dir():
            return candidate
    raise FileNotFoundError("contracts directory not found")


def test_tool_specs_match_contracts() -> None:
    """验证生成规格与契约文件在名称、描述及入出参 schema 上完全一致。"""
    tools_dir = _contracts_dir() / "mcp" / "tools"
    contract_tools = []
    for path in sorted(tools_dir.glob("*.json")):
        tool = json.loads(path.read_text(encoding="utf-8"))
        # 仅比对属于 mcp-intel 服务的工具契约
        if tool["service"] == "mcp-intel":
            contract_tools.append(tool)
    contract_tools.sort(key=lambda tool: tool["name"])
    assert [spec.name for spec in TOOL_SPECS] == [tool["name"] for tool in contract_tools]
    for spec, tool in zip(TOOL_SPECS, contract_tools, strict=True):
        assert spec.description == tool["description"]
        assert spec.input_schema == tool["inputSchema"]
        assert spec.output_schema == tool["outputSchema"]
