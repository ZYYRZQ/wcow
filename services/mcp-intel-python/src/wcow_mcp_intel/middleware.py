"""mcp-intel 服务链路追踪中间件。

解析追踪请求头、绑定上下文、回写响应头并记录访问日志，异常时记录 error 日志后重抛。
"""

from __future__ import annotations

import logging
import time
from collections.abc import Awaitable, Callable

from starlette.middleware.base import BaseHTTPMiddleware
from starlette.requests import Request
from starlette.responses import Response

from wcow_mcp_intel.logging_setup import bind_trace, reset_trace, resolve_trace

logger = logging.getLogger(__name__)


class TraceLogMiddleware(BaseHTTPMiddleware):
    """链路追踪与访问日志中间件。"""

    async def dispatch(
        self, request: Request, call_next: Callable[[Request], Awaitable[Response]]
    ) -> Response:
        """解析追踪头、绑定上下文、回写响应头并记录访问日志。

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
            if not (request.url.path == "/healthz" and response.status_code < 400):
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
