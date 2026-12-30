package com.wcow.platform.gateway.logging;

import com.wcow.platform.common.trace.TraceConstant;
import com.wcow.platform.common.trace.TraceContextDto;
import org.apache.logging.log4j.ThreadContext;
import org.slf4j.Logger;

/**
 * 网关日志上下文助手。
 *
 * <p>网关运行在 Reactor 线程模型下，无法依赖 Servlet ThreadLocal 传播上下文； 调用日志前显式写入 Log4j2
 * ThreadContext，输出完成后清理，确保日志携带 traceId 与 step。
 */
public final class TraceContextLog {

  /** 私有构造，禁止实例化工具类。 */
  private TraceContextLog() {}

  /**
   * 输出带追踪上下文的 INFO 日志。
   *
   * @param logger 目标日志器
   * @param trace 追踪上下文，可为 null
   * @param message 日志消息
   */
  public static void info(Logger logger, TraceContextDto trace, String message) {
    put(trace);
    try {
      logger.info(message);
    } finally {
      clear();
    }
  }

  /**
   * 输出带追踪上下文的 WARN 日志。
   *
   * @param logger 目标日志器
   * @param trace 追踪上下文，可为 null
   * @param message 日志消息
   */
  public static void warn(Logger logger, TraceContextDto trace, String message) {
    put(trace);
    try {
      logger.warn(message);
    } finally {
      clear();
    }
  }

  /**
   * 输出带追踪上下文与异常对象的 ERROR 日志。
   *
   * @param logger 目标日志器
   * @param trace 追踪上下文，可为 null
   * @param message 日志消息
   * @param error 异常对象，可为 null
   */
  public static void error(Logger logger, TraceContextDto trace, String message, Throwable error) {
    put(trace);
    try {
      logger.error(message, error);
    } finally {
      clear();
    }
  }

  /**
   * 将追踪上下文写入 ThreadContext。
   *
   * @param trace 追踪上下文
   */
  private static void put(TraceContextDto trace) {
    if (trace == null) {
      return;
    }
    ThreadContext.put(TraceConstant.TRACE_ID_CONTEXT_KEY, trace.traceId());
    ThreadContext.put(TraceConstant.TRACE_STEP_CONTEXT_KEY, Long.toString(trace.step()));
  }

  /** 清理 ThreadContext 中的追踪键。 */
  private static void clear() {
    ThreadContext.remove(TraceConstant.TRACE_ID_CONTEXT_KEY);
    ThreadContext.remove(TraceConstant.TRACE_STEP_CONTEXT_KEY);
  }
}
