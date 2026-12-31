package com.wcow.platform.common.error;

import java.util.Locale;

/**
 * 平台统一错误码枚举。
 *
 * <p>每个枚举项包含对外错误码（枚举名）、HTTP 状态码与是否可重试标识， 与 contracts/common/error.schema.json 中的 code 枚举保持一一对应。
 */
public enum ErrorCode {
  /** 请求参数非法，对应 HTTP 400，不可重试。 */
  INVALID_ARGUMENT(400, false),
  /** 未认证，对应 HTTP 401，不可重试。 */
  UNAUTHENTICATED(401, false),
  /** 无权限访问，对应 HTTP 403，不可重试。 */
  PERMISSION_DENIED(403, false),
  /** 资源不存在，对应 HTTP 404，不可重试。 */
  NOT_FOUND(404, false),
  /** 资源状态冲突，对应 HTTP 409，不可重试。 */
  CONFLICT(409, false),
  /** 触发限流，对应 HTTP 429，可重试。 */
  RATE_LIMITED(429, true),
  /** 服务内部错误，对应 HTTP 500，不可重试。 */
  INTERNAL(500, false),
  /** 功能未实现，对应 HTTP 501，不可重试。 */
  NOT_IMPLEMENTED(501, false),
  /** 上游服务错误，对应 HTTP 502，可重试。 */
  UPSTREAM_ERROR(502, true),
  /** 熔断器打开，对应 HTTP 503，可重试。 */
  CIRCUIT_OPEN(503, true),
  /** 调用超时，对应 HTTP 504，可重试。 */
  TIMEOUT(504, true),
  /** 路径越出允许根目录，对应 HTTP 400，不可重试。 */
  PATH_OUT_OF_ROOT(400, false),
  /** 沙箱执行超时，对应 HTTP 400，不可重试。 */
  SANDBOX_TIMEOUT(400, false),
  /** 沙箱资源超限，对应 HTTP 400，不可重试。 */
  SANDBOX_RESOURCE_EXCEEDED(400, false),
  /** 沙箱网络访问被拒绝，对应 HTTP 400，不可重试。 */
  SANDBOX_NETWORK_DENIED(400, false),
  /** 违反沙箱隔离约束，对应 HTTP 400，不可重试。 */
  SANDBOX_ISOLATION_VIOLATION(400, false),
  /** 请求方法不允许，对应 HTTP 405，不可重试。 */
  METHOD_NOT_ALLOWED(405, false),
  /** 请求媒体类型不支持，对应 HTTP 415，不可重试。 */
  UNSUPPORTED_MEDIA_TYPE(415, false),
  /** 幂等键已用于不同请求体，对应 HTTP 422，不可重试。 */
  IDEMPOTENCY_CONFLICT(422, false);

  /** 该错误码对应的 HTTP 状态码。 */
  private final int httpStatus;

  /** 该错误码是否允许调用方重试。 */
  private final boolean retryable;

  /**
   * 构造错误码枚举项。
   *
   * @param httpStatus 对应的 HTTP 状态码
   * @param retryable 是否允许调用方重试
   */
  ErrorCode(int httpStatus, boolean retryable) {
    this.httpStatus = httpStatus;
    this.retryable = retryable;
  }

  /**
   * 获取对外错误码字符串，即枚举名称。
   *
   * @return 错误码字符串
   */
  public String getCode() {
    return name();
  }

  /**
   * 获取对应的 HTTP 状态码。
   *
   * @return HTTP 状态码
   */
  public int getHttpStatus() {
    return httpStatus;
  }

  /**
   * 判断该错误码是否允许调用方重试。
   *
   * @return true 表示可重试
   */
  public boolean isRetryable() {
    return retryable;
  }

  /**
   * 获取 RFC 9457 问题类型 URI。
   *
   * @return 形如 {@code https://wcow.local/errors/{kebab-case-code}} 的稳定类型 URI
   */
  public String getTypeUri() {
    return "https://wcow.local/errors/" + name().toLowerCase(Locale.ROOT).replace('_', '-');
  }
}
