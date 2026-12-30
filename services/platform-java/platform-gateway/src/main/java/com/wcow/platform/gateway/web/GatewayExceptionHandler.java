package com.wcow.platform.gateway.web;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.ErrorDto;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.common.trace.TraceConstant;
import com.wcow.platform.common.trace.TraceContextDto;
import com.wcow.platform.gateway.logging.TraceContextLog;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ServerWebExchange;

/**
 * platform-gateway 全局异常处理器。
 *
 * <p>将网关控制器抛出的异常统一转换为契约定义的 {@link ErrorDto} 结构， 并根据错误码映射 HTTP 状态码。
 */
@RestControllerAdvice
public class GatewayExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(GatewayExceptionHandler.class);

  /**
   * 处理业务层主动抛出的 {@link PlatformException}。
   *
   * @param exception 携带错误码、消息与详情上下文的平台异常
   * @param exchange 当前请求响应交换对象
   * @return 状态码与错误码一致的统一错误响应
   */
  @ExceptionHandler(PlatformException.class)
  public ResponseEntity<ErrorDto> handlePlatformException(
      PlatformException exception, ServerWebExchange exchange) {
    TraceContextDto trace = resolveTrace(exchange);
    ErrorCode code = exception.getCode();
    TraceContextLog.error(log, trace, "gateway platform exception", exception);
    return ResponseEntity.status(code.getHttpStatus())
        .body(
            new ErrorDto(
                code.getCode(),
                exception.getMessage(),
                trace.traceId(),
                code.isRetryable(),
                exception.getDetails()));
  }

  /**
   * 兜底处理未被上述处理器覆盖的异常，并记录错误日志。
   *
   * @param exception 未预期异常
   * @param exchange 当前请求响应交换对象
   * @return 500 的 INTERNAL 错误响应
   */
  @ExceptionHandler(Exception.class)
  public ResponseEntity<ErrorDto> handleUnexpected(
      Exception exception, ServerWebExchange exchange) {
    TraceContextDto trace = resolveTrace(exchange);
    TraceContextLog.error(log, trace, "Unhandled gateway exception", exception);
    return ResponseEntity.status(ErrorCode.INTERNAL.getHttpStatus())
        .body(
            new ErrorDto(
                ErrorCode.INTERNAL.getCode(),
                "服务内部错误",
                trace.traceId(),
                ErrorCode.INTERNAL.isRetryable(),
                null));
  }

  /**
   * 从 exchange 属性读取追踪上下文，缺失时生成兜底上下文。
   *
   * @param exchange 当前请求响应交换对象
   * @return 追踪上下文
   */
  private TraceContextDto resolveTrace(ServerWebExchange exchange) {
    TraceContextDto trace = exchange.getAttribute(TraceConstant.TRACE_CONTEXT_ATTRIBUTE);
    if (trace != null) {
      return trace;
    }
    return new TraceContextDto(
        UUID.randomUUID().toString().replace("-", ""), TraceConstant.DEFAULT_STEP);
  }
}
