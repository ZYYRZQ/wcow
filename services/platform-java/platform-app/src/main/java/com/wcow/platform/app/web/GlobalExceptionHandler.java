package com.wcow.platform.app.web;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.ErrorDto;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.common.trace.TraceConstant;
import com.wcow.platform.common.trace.TraceContextDto;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * platform-app 全局异常处理器。
 *
 * <p>统一将控制器抛出的异常转换为契约定义的 {@link ErrorDto} 结构，并按错误码映射 HTTP 状态码； 覆盖平台业务异常、未知路径、参数校验失败与未预期异常四类场景。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

  /**
   * 处理业务层主动抛出的 {@link PlatformException}。
   *
   * @param exception 携带错误码、消息与详情上下文的平台异常
   * @param request 当前 HTTP 请求，用于提取链路追踪标识
   * @return 状态码与错误码一致的统一错误响应
   */
  @ExceptionHandler(PlatformException.class)
  public ResponseEntity<ErrorDto> handlePlatformException(
      PlatformException exception, HttpServletRequest request) {
    ErrorCode code = exception.getCode();
    return build(code, exception.getMessage(), exception.getDetails(), request);
  }

  /**
   * 处理请求路径不存在的情况。
   *
   * @param exception 静态资源未找到异常
   * @param request 当前 HTTP 请求
   * @return 404 的 NOT_FOUND 错误响应
   */
  @ExceptionHandler(NoResourceFoundException.class)
  public ResponseEntity<ErrorDto> handleNoResourceFound(
      NoResourceFoundException exception, HttpServletRequest request) {
    return build(ErrorCode.NOT_FOUND, "资源不存在", null, request);
  }

  /**
   * 处理请求体参数校验失败的情况。
   *
   * @param exception Spring 参数校验异常
   * @param request 当前 HTTP 请求
   * @return 400 的 INVALID_ARGUMENT 错误响应
   */
  @ExceptionHandler(MethodArgumentNotValidException.class)
  public ResponseEntity<ErrorDto> handleValidation(
      MethodArgumentNotValidException exception, HttpServletRequest request) {
    return build(ErrorCode.INVALID_ARGUMENT, "参数非法", null, request);
  }

  /**
   * 兜底处理未被上述处理器覆盖的异常，并记录错误日志。
   *
   * @param exception 未预期异常
   * @param request 当前 HTTP 请求
   * @return 500 的 INTERNAL 错误响应
   */
  @ExceptionHandler(Exception.class)
  public ResponseEntity<ErrorDto> handleUnexpected(
      Exception exception, HttpServletRequest request) {
    log.error("Unhandled exception", exception);
    return build(ErrorCode.INTERNAL, "服务内部错误", null, request);
  }

  /**
   * 按错误码组装统一错误响应。
   *
   * @param code 错误码枚举，决定响应状态码、重试标识与错误码字符串
   * @param message 对外错误消息
   * @param details 附加详情，可为 null
   * @param request 当前 HTTP 请求，用于获取 traceId
   * @return 包含 {@link ErrorDto} 的响应实体
   */
  private ResponseEntity<ErrorDto> build(
      ErrorCode code,
      String message,
      java.util.Map<String, Object> details,
      HttpServletRequest request) {
    ErrorDto body =
        new ErrorDto(code.getCode(), message, traceId(request), code.isRetryable(), details);
    return ResponseEntity.status(code.getHttpStatus()).body(body);
  }

  /**
   * 从请求属性中提取 traceId；若过滤器未写入或为空则生成新的无连字符 UUID。
   *
   * @param request 当前 HTTP 请求
   * @return 非空 traceId 字符串
   */
  private String traceId(HttpServletRequest request) {
    Object value = request.getAttribute(TraceConstant.TRACE_CONTEXT_ATTRIBUTE);
    // 优先读取过滤器写入的追踪上下文，缺失时兜底生成无连字符 UUID
    if (value instanceof TraceContextDto trace && StringUtils.hasText(trace.traceId())) {
      return trace.traceId();
    }
    return UUID.randomUUID().toString().replace("-", "");
  }
}
