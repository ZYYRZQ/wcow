"""orchestrator 服务启动入口。

先配置统一 JSON 日志，再使用 uvicorn 启动 FastAPI 应用，监听 0.0.0.0:8000。
"""

import uvicorn

from wcow_orchestrator.app import create_app
from wcow_orchestrator.logging_setup import configure_logging


def main() -> None:
    """配置日志并创建应用通过 uvicorn 启动服务。"""
    configure_logging("orchestrator")
    uvicorn.run(create_app(), host="0.0.0.0", port=8000, log_config=None, access_log=False)


if __name__ == "__main__":
    main()
