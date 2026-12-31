package com.wcow.platform.web;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.ErrorDto;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.common.trace.TraceConstant;
import com.wcow.platform.common.trace.TraceContextDto;
import com.wcow.platform.logging.TraceContextLog;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.support.WebExchangeBindException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;

/**
 * platform-app 全局异常处理器。
 *
 * <p>统一将控制器抛出的异常转换为契约定义的 {@link ErrorDto} 结构，并按错误码映射 HTTP 状态码； 覆盖平台业务异常、状态码异常、参数校验失败与未预期异常四类场景。
 */
@RestControllerAdvice
public class PlatformExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(PlatformExceptionHandler.class);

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
    // 仅 5xx 记录 ERROR 日志，4xx 由访问日志按 WARN 记录
    if (code.getHttpStatus() >= 500) {
      TraceContextLog.error(log, trace, "platform exception", exception);
    }
    return build(code, exception.getMessage(), exception.getDetails(), exchange);
  }

  /**
   * 处理框架抛出的状态码异常，404 归一为 NOT_FOUND 错误载体，其余状态原样返回空响应体。
   *
   * @param exception 状态码异常
   * @param exchange 当前请求响应交换对象
   * @return 404 返回 NOT_FOUND 错误响应，其余返回对应状态码的空响应
   */
  @ExceptionHandler(ResponseStatusException.class)
  public ResponseEntity<ErrorDto> handleResponseStatus(
      ResponseStatusException exception, ServerWebExchange exchange) {
    if (exception.getStatusCode().value() == ErrorCode.NOT_FOUND.getHttpStatus()) {
      return build(ErrorCode.NOT_FOUND, "资源不存在", null, exchange);
    }
    return ResponseEntity.status(exception.getStatusCode()).build();
  }

  /**
   * 处理请求体参数校验失败的情况。
   *
   * @param exception Spring 响应式参数校验异常
   * @param exchange 当前请求响应交换对象
   * @return 400 的 INVALID_ARGUMENT 错误响应
   */
  @ExceptionHandler(WebExchangeBindException.class)
  public ResponseEntity<ErrorDto> handleValidation(
      WebExchangeBindException exception, ServerWebExchange exchange) {
    return build(ErrorCode.INVALID_ARGUMENT, "参数非法", null, exchange);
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
    TraceContextLog.error(log, trace, "Unhandled exception", exception);
    return build(ErrorCode.INTERNAL, "服务内部错误", null, exchange);
  }

  /**
   * 按错误码组装统一错误响应。
   *
   * @param code 错误码枚举，决定响应状态码、重试标识与错误码字符串
   * @param message 对外错误消息
   * @param details 附加详情，可为 null
   * @param exchange 当前请求响应交换对象，用于获取 traceId
   * @return 包含 {@link ErrorDto} 的响应实体
   */
  private ResponseEntity<ErrorDto> build(
      ErrorCode code, String message, Map<String, Object> details, ServerWebExchange exchange) {
    TraceContextDto trace = resolveTrace(exchange);
    ErrorDto body =
        new ErrorDto(code.getCode(), message, trace.traceId(), code.isRetryable(), details);
    return ResponseEntity.status(code.getHttpStatus()).body(body);
  }

  /**
   * 从 exchange 属性读取追踪上下文，缺失时生成兜底上下文并写回属性。
   *
   * @param exchange 当前请求响应交换对象
   * @return 追踪上下文
   */
  private TraceContextDto resolveTrace(ServerWebExchange exchange) {
    TraceContextDto trace = exchange.getAttribute(TraceConstant.TRACE_CONTEXT_ATTRIBUTE);
    if (trace != null) {
      return trace;
    }
    TraceContextDto fallback =
        new TraceContextDto(
            UUID.randomUUID().toString().replace("-", ""), TraceConstant.DEFAULT_STEP);
    // 写回属性保证同一次请求内日志与响应使用同一 traceId
    exchange.getAttributes().put(TraceConstant.TRACE_CONTEXT_ATTRIBUTE, fallback);
    return fallback;
  }
}
