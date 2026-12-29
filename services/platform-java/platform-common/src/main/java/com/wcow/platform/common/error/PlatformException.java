package com.wcow.platform.common.error;

import java.util.Map;

/**
 * 平台业务异常。
 *
 * <p>携带统一错误码与可选的详情上下文，由各服务全局异常处理器转换为 {@link ErrorDto}。
 */
public class PlatformException extends RuntimeException {

  /** 错误码枚举。 */
  private final ErrorCode code;

  /** 附加错误详情，可为 null。 */
  private final Map<String, Object> details;

  /**
   * 构造不带详情上下文的平台异常。
   *
   * @param code 错误码
   * @param message 错误消息
   */
  public PlatformException(ErrorCode code, String message) {
    this(code, message, null);
  }

  /**
   * 构造带详情上下文的平台异常。
   *
   * @param code 错误码
   * @param message 错误消息
   * @param details 附加错误详情，可为 null
   */
  public PlatformException(ErrorCode code, String message, Map<String, Object> details) {
    super(message);
    this.code = code;
    this.details = details;
  }

  /**
   * 获取错误码。
   *
   * @return 错误码枚举
   */
  public ErrorCode getCode() {
    return code;
  }

  /**
   * 获取附加错误详情。
   *
   * @return 详情映射，可能为 null
   */
  public Map<String, Object> getDetails() {
    return details;
  }
}
