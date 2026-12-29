"""orchestrator 服务应用模块。

创建 FastAPI 应用并注册健康检查接口，后续编排相关路由在此扩展。
"""

from fastapi import FastAPI


def create_app() -> FastAPI:
    """创建并配置 orchestrator 的 FastAPI 应用。

    返回：
        已注册 ``/health`` 健康检查路由的 FastAPI 实例。
    """
    app = FastAPI(title="wcow-orchestrator")

    @app.get("/health")
    def health() -> dict[str, str]:
        """健康检查接口。

        返回：
            包含服务状态与名称的字典 ``{"status": "ok", "service": "orchestrator"}``。
        """
        return {"status": "ok", "service": "orchestrator"}

    return app
