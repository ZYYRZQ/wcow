"""orchestrator 服务统一 JSON 日志与追踪上下文模块。

提供追踪上下文解析与 ContextVar 绑定、单行 JSON 日志格式化器以及根日志器配置，
保证服务全部日志符合 contracts/common/log.schema.json 约定的字段与时间格式。
"""

from __future__ import annotations

import json
import logging
import os
import sys
import traceback
import uuid
from contextvars import ContextVar, Token
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from typing import Any

# 固定东八区时区，日志时间戳统一输出 +08:00
CST = timezone(timedelta(hours=8))

# long 最大值，超出该范围的 step 视为非法
MAX_STEP = 2**63 - 1

# 当前请求追踪上下文，未绑定时为 None
_TRACE_CONTEXT: ContextVar[TraceContext | None] = ContextVar("trace_context", default=None)

# 日志记录器标准属性集合，非标准属性作为附加字段输出到根对象
_STANDARD_ATTRS: frozenset[str] = frozenset(
    logging.LogRecord("", logging.INFO, "", 0, "", (), None).__dict__.keys()
) | {"message", "asctime"}

# 日志级别名称到契约枚举值的映射
_LEVEL_MAP = {
    "DEBUG": "DEBUG",
    "INFO": "INFO",
    "WARNING": "WARN",
    "ERROR": "ERROR",
    "CRITICAL": "ERROR",
}

# 需要统一交由根日志器输出的第三方日志器名称
_THIRD_PARTY_LOGGERS = ("uvicorn", "uvicorn.error", "uvicorn.access", "fastmcp", "httpx")

# 控制日志级别阈值的环境变量名
LOG_LEVEL_ENV = "WCOW_LOG_LEVEL"

# 契约允许的日志级别名称到 logging 数值级别的映射
_ALLOWED_LOG_LEVELS: dict[str, int] = {
    "DEBUG": logging.DEBUG,
    "INFO": logging.INFO,
    "WARN": logging.WARNING,
    "ERROR": logging.ERROR,
}


@dataclass(frozen=True)
class TraceContext:
    """链路追踪上下文。

    属性：
        trace_id: 跨服务透传的链路追踪标识。
        step: 当前服务在单条 trace 内的业务步骤序号，最小为 1。
    """

    trace_id: str
    step: int


def resolve_trace(trace_id: str | None, step: str | None) -> TraceContext:
    """根据请求头解析追踪上下文。

    参数：
        trace_id: 请求头 X-Trace-Id 原始值。
        step: 请求头 X-Trace-Step 原始值。
    返回：
        解析或生成的 TraceContext，非法 traceId 生成去除连字符的 UUID，非法 step 取 1。
    """
    normalized_id = trace_id.strip() if trace_id is not None else ""
    if not normalized_id:
        normalized_id = uuid.uuid4().hex
    parsed_step = 1
    if step is not None:
        candidate = step.strip()
        if candidate:
            try:
                value = int(candidate)
            except ValueError:
                value = 0
            if 1 <= value <= MAX_STEP:
                parsed_step = value
    return TraceContext(trace_id=normalized_id, step=parsed_step)


def bind_trace(trace: TraceContext) -> Token[TraceContext | None]:
    """将追踪上下文绑定到当前执行上下文。

    参数：
        trace: 追踪上下文。
    返回：
        用于恢复上下文的 Token。
    """
    return _TRACE_CONTEXT.set(trace)


def reset_trace(token: Token[TraceContext | None]) -> None:
    """根据 Token 恢复之前的追踪上下文。

    参数：
        token: bind_trace 返回的 Token。
    """
    _TRACE_CONTEXT.reset(token)


def current_trace() -> TraceContext | None:
    """读取当前执行上下文的追踪上下文。

    返回：
        已绑定的 TraceContext；未绑定时返回 None。
    """
    return _TRACE_CONTEXT.get()


class JsonFormatter(logging.Formatter):
    """统一 JSON 日志格式化器。

    输出字段固定包含 timestamp、level、service、logger、message，
    存在追踪上下文时追加 traceId 与 step，存在异常时追加结构化 error 对象，
    记录中的非标准属性写入根对象。
    """

    def __init__(self, service: str) -> None:
        """初始化格式化器。

        参数：
            service: 服务标识，写入每条日志的 service 字段。
        """
        super().__init__()
        self.service = service

    def format(self, record: logging.LogRecord) -> str:
        """将日志记录格式化为单行 JSON 字符串。

        参数：
            record: Python 标准日志记录。
        返回：
            单行 JSON 字符串。
        """
        payload: dict[str, Any] = {
            "timestamp": datetime.now(CST).isoformat(timespec="milliseconds"),
            "level": _LEVEL_MAP.get(record.levelname, "INFO"),
            "service": self.service,
        }
        trace = current_trace()
        if trace is not None:
            payload["traceId"] = trace.trace_id
            payload["step"] = trace.step
        payload["logger"] = record.name
        payload["message"] = record.getMessage()
        exc_info = record.exc_info
        if isinstance(exc_info, tuple) and exc_info[0] is not None:
            payload["error"] = _format_error(exc_info)
        for key, value in record.__dict__.items():
            if key in _STANDARD_ATTRS or key.startswith("_"):
                continue
            if key in payload:
                continue
            payload[key] = value
        return json.dumps(payload, ensure_ascii=False, default=str, separators=(",", ":"))


def _format_error(exc_info: Any) -> dict[str, Any]:
    """将异常信息转换为结构化 error 对象。

    参数：
        exc_info: 异常类型、异常实例与堆栈信息的元组。
    返回：
        包含 type、message、stack 字段的字典。
    """
    exc_type, exc_value, exc_tb = exc_info
    type_name = exc_type.__name__ if exc_type is not None else "Exception"
    message = str(exc_value) if exc_value is not None and str(exc_value) else type_name
    stack = "".join(traceback.format_exception(exc_type, exc_value, exc_tb))
    return {"type": type_name, "message": message, "stack": stack}


def resolve_log_level(raw: str | None) -> tuple[int, str, bool]:
    """解析 WCOW_LOG_LEVEL 环境变量。

    参数：
        raw: 环境变量原始值，未设置时为 None。
    返回：
        (logging 数值级别, 规范级别名, 是否非法回退)；未设置或空白默认 INFO，
        非法值回退 INFO 并返回 True。
    """
    candidate = raw.strip().upper() if isinstance(raw, str) else ""
    if not candidate:
        return logging.INFO, "INFO", False
    if candidate in _ALLOWED_LOG_LEVELS:
        return _ALLOWED_LOG_LEVELS[candidate], candidate, False
    return logging.INFO, "INFO", True


def configure_logging(service: str) -> None:
    """配置根日志器与第三方日志器统一输出 JSON 到 stdout。

    参数：
        service: 服务标识。
    """
    formatter = JsonFormatter(service)
    handler = logging.StreamHandler(sys.stdout)
    handler.setFormatter(formatter)
    root = logging.getLogger()
    root.handlers.clear()
    root.addHandler(handler)
    # 将 Python warnings 输出接入统一 JSON 日志
    logging.captureWarnings(True)
    for name in _THIRD_PARTY_LOGGERS:
        third_party = logging.getLogger(name)
        third_party.handlers.clear()
        third_party.propagate = True
    raw_level = os.environ.get(LOG_LEVEL_ENV)
    level_value, level_name, invalid = resolve_log_level(raw_level)
    root.setLevel(level_value)
    logger = logging.getLogger(__name__)
    if invalid:
        logger.warning("WCOW_LOG_LEVEL 非法，回退 INFO: %s", raw_level)
    logger.info("日志级别已生效: %s", level_name)
