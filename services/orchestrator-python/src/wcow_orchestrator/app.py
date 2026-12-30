"""orchestrator 服务应用模块。

创建 FastAPI 应用并注册健康检查接口与链路追踪中间件，后续编排相关路由在此扩展。
"""

from __future__ import annotations

import logging
import time
from collections.abc import Awaitable, Callable

from fastapi import FastAPI, Request, Response

from wcow_orchestrator.logging_setup import bind_trace, reset_trace, resolve_trace

logger = logging.getLogger(__name__)


def create_app() -> FastAPI:
    """创建并配置 orchestrator 的 FastAPI 应用。

    返回：
        已注册追踪中间件与 ``/health`` 健康检查路由的 FastAPI 实例。
    """
    app = FastAPI(title="wcow-orchestrator")

    @app.middleware("http")
    async def trace_middleware(
        request: Request, call_next: Callable[[Request], Awaitable[Response]]
    ) -> Response:
        """解析追踪请求头、绑定上下文、回写响应头并记录访问日志。

        参数：
            request: 当前请求对象。
            call_next: 下游请求处理函数。
        返回：
            下游响应对象。
        """
        trace = resolve_trace(request.headers.get("X-Trace-Id"), request.headers.get("X-Trace-Step"))
        token = bind_trace(trace)
        start = time.perf_counter()
        try:
            response = await call_next(request)
            response.headers["X-Trace-Id"] = trace.trace_id
            response.headers["X-Trace-Step"] = str(trace.step)
            duration_ms = int((time.perf_counter() - start) * 1000)
            # 健康检查成功请求不记录访问日志，避免容器探针产生日志噪声
            if not (request.url.path == "/health" and response.status_code < 400):
                message = (
                    f"request completed method={request.method} path={request.url.path}"
                    f" status={response.status_code} durationMs={duration_ms}"
                )
                # 按响应状态码映射访问日志级别
                if response.status_code >= 500:
                    logger.error(message)
                elif response.status_code >= 400:
                    logger.warning(message)
                else:
                    logger.info(message)
            return response
        except Exception:
            duration_ms = int((time.perf_counter() - start) * 1000)
            logger.exception(
                f"request failed method={request.method} path={request.url.path}"
                f" durationMs={duration_ms}"
            )
            raise
        finally:
            reset_trace(token)

    @app.get("/health")
    def health() -> dict[str, str]:
        """健康检查接口。

        返回：
            包含服务状态与名称的字典 ``{"status": "ok", "service": "orchestrator"}``。
        """
        return {"status": "ok", "service": "orchestrator"}

    return app
