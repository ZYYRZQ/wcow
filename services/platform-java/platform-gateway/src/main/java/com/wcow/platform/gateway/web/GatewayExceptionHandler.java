package com.wcow.platform.gateway.web;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.ErrorDto;
import com.wcow.platform.common.error.PlatformException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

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
   * @return 状态码与错误码一致的统一错误响应
   */
  @ExceptionHandler(PlatformException.class)
  public ResponseEntity<ErrorDto> handlePlatformException(PlatformException exception) {
    ErrorCode code = exception.getCode();
    return ResponseEntity.status(code.getHttpStatus())
        .body(
            new ErrorDto(
                code.getCode(),
                exception.getMessage(),
                UUID.randomUUID().toString(),
                code.isRetryable(),
                exception.getDetails()));
  }

  /**
   * 兜底处理未被上述处理器覆盖的异常，并记录错误日志。
   *
   * @param exception 未预期异常
   * @return 500 的 INTERNAL 错误响应
   */
  @ExceptionHandler(Exception.class)
  public ResponseEntity<ErrorDto> handleUnexpected(Exception exception) {
    log.error("Unhandled gateway exception", exception);
    return ResponseEntity.status(ErrorCode.INTERNAL.getHttpStatus())
        .body(
            new ErrorDto(
                ErrorCode.INTERNAL.getCode(),
                "服务内部错误",
                UUID.randomUUID().toString(),
                ErrorCode.INTERNAL.isRetryable(),
                null));
  }
}
