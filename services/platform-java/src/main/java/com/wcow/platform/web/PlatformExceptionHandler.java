package com.wcow.platform.web;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.common.error.ProblemDto;
import com.wcow.platform.common.trace.TraceConstant;
import com.wcow.platform.common.trace.TraceContextDto;
import com.wcow.platform.logging.TraceContextLog;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.support.WebExchangeBindException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;

/**
 * platform-app 全局异常处理器。
 *
 * <p>统一将控制器抛出的异常转换为契约定义的 {@link ProblemDto} 结构，响应媒体类型固定为 {@code application/problem+json}，并按错误码映射
 * HTTP 状态码；覆盖平台业务异常、状态码异常、 参数校验失败与未预期异常四类场景。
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
  public ResponseEntity<ProblemDto> handlePlatformException(
      PlatformException exception, ServerWebExchange exchange) {
    TraceContextDto trace = resolveTrace(exchange);
    ErrorCode code = exception.getCode();
    // 仅 5xx 记录 ERROR 日志，4xx 由访问日志按 WARN 记录
    if (code.getHttpStatus() >= 500) {
      TraceContextLog.error(log, trace, "platform exception", exception);
    }
    return build(
        code, code.getHttpStatus(), exception.getMessage(), exception.getDetails(), exchange, null);
  }

  /**
   * 处理框架抛出的状态码异常，按状态码映射错误码生成错误体并合并异常自带响应头。
   *
   * @param exception 状态码异常
   * @param exchange 当前请求响应交换对象
   * @return 携带异常响应头与问题详情的错误响应
   */
  @ExceptionHandler(ResponseStatusException.class)
  public ResponseEntity<ProblemDto> handleResponseStatus(
      ResponseStatusException exception, ServerWebExchange exchange) {
    int status = exception.getStatusCode().value();
    ErrorCode code = mapStatus(status);
    String detail =
        StringUtils.hasText(exception.getReason()) ? exception.getReason() : defaultDetail(code);
    return build(code, status, detail, null, exchange, exception.getHeaders());
  }

  /**
   * 处理请求体参数校验失败的情况。
   *
   * @param exception Spring 响应式参数校验异常
   * @param exchange 当前请求响应交换对象
   * @return 400 的 INVALID_ARGUMENT 错误响应
   */
  @ExceptionHandler(WebExchangeBindException.class)
  public ResponseEntity<ProblemDto> handleValidation(
      WebExchangeBindException exception, ServerWebExchange exchange) {
    return build(
        ErrorCode.INVALID_ARGUMENT,
        ErrorCode.INVALID_ARGUMENT.getHttpStatus(),
        "参数非法",
        null,
        exchange,
        null);
  }

  /**
   * 兜底处理未被上述处理器覆盖的异常，并记录错误日志。
   *
   * @param exception 未预期异常
   * @param exchange 当前请求响应交换对象
   * @return 500 的 INTERNAL 错误响应
   */
  @ExceptionHandler(Exception.class)
  public ResponseEntity<ProblemDto> handleUnexpected(
      Exception exception, ServerWebExchange exchange) {
    TraceContextDto trace = resolveTrace(exchange);
    TraceContextLog.error(log, trace, "Unhandled exception", exception);
    return build(
        ErrorCode.INTERNAL, ErrorCode.INTERNAL.getHttpStatus(), "服务内部错误", null, exchange, null);
  }

  /**
   * 按错误码组装统一错误响应。
   *
   * @param code 错误码枚举，决定类型 URI、错误码字符串与重试标识
   * @param status HTTP 响应状态码
   * @param detail 对外错误消息
   * @param details 附加详情，可为 null
   * @param exchange 当前请求响应交换对象，用于获取 traceId 与请求路径
   * @param headers 需要合并的响应头，可为 null
   * @return 包含 {@link ProblemDto} 的响应实体
   */
  private ResponseEntity<ProblemDto> build(
      ErrorCode code,
      int status,
      String detail,
      Map<String, Object> details,
      ServerWebExchange exchange,
      HttpHeaders headers) {
    TraceContextDto trace = resolveTrace(exchange);
    ProblemDto body =
        ProblemDto.create(
            code,
            status,
            detail,
            exchange.getRequest().getPath().value(),
            trace.traceId(),
            details);
    ResponseEntity.BodyBuilder builder = ResponseEntity.status(status);
    if (headers != null && !headers.isEmpty()) {
      builder.headers(headers);
    }
    return builder.contentType(MediaType.APPLICATION_PROBLEM_JSON).body(body);
  }

  /**
   * 将 HTTP 状态码映射为平台错误码。
   *
   * @param status HTTP 状态码
   * @return 对应的错误码；未登记状态码归一为 INTERNAL
   */
  private static ErrorCode mapStatus(int status) {
    return switch (status) {
      case 400 -> ErrorCode.INVALID_ARGUMENT;
      case 401 -> ErrorCode.UNAUTHENTICATED;
      case 403 -> ErrorCode.PERMISSION_DENIED;
      case 404 -> ErrorCode.NOT_FOUND;
      case 405 -> ErrorCode.METHOD_NOT_ALLOWED;
      case 409 -> ErrorCode.CONFLICT;
      case 415 -> ErrorCode.UNSUPPORTED_MEDIA_TYPE;
      case 429 -> ErrorCode.RATE_LIMITED;
      case 501 -> ErrorCode.NOT_IMPLEMENTED;
      default -> ErrorCode.INTERNAL;
    };
  }

  /**
   * 获取错误码的默认错误描述。
   *
   * @param code 错误码
   * @return 默认中文错误描述
   */
  private static String defaultDetail(ErrorCode code) {
    return switch (code) {
      case INVALID_ARGUMENT -> "参数非法";
      case UNAUTHENTICATED -> "未认证";
      case PERMISSION_DENIED -> "无权限";
      case NOT_FOUND -> "资源不存在";
      case METHOD_NOT_ALLOWED -> "请求方法不允许";
      case CONFLICT -> "资源冲突";
      case UNSUPPORTED_MEDIA_TYPE -> "不支持的媒体类型";
      case RATE_LIMITED -> "请求过于频繁";
      case NOT_IMPLEMENTED -> "未实现";
      default -> "服务内部错误";
    };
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
