"""orchestrator 服务启动入口。

使用 uvicorn 启动 FastAPI 应用，监听 0.0.0.0:8000。
"""

import uvicorn

from wcow_orchestrator.app import create_app


def main() -> None:
    """创建应用并通过 uvicorn 启动服务。"""
    uvicorn.run(create_app(), host="0.0.0.0", port=8000)


if __name__ == "__main__":
    main()
