package com.wcow.platform.common.error;

import java.util.Map;

/**
 * HTTP 错误响应载体，遵循 RFC 9457 的 {@code application/problem+json} 结构。
 *
 * <p>必含 {@code type}、{@code title}、{@code status}、{@code detail}、{@code instance}， 并保留平台扩展成员 {@code
 * code}、{@code traceId}、{@code retryable}、{@code details}。
 *
 * @param type 问题类型 URI
 * @param title 问题类型简短标题
 * @param status HTTP 状态码
 * @param detail 面向调用方的具体错误描述
 * @param instance 请求路径
 * @param code 错误码字符串，取值来自 {@link ErrorCode#getCode()}
 * @param traceId 链路追踪标识
 * @param retryable 是否允许调用方重试
 * @param details 附加错误详情，可为 null
 */
public record ProblemDto(
    String type,
    String title,
    int status,
    String detail,
    String instance,
    String code,
    String traceId,
    boolean retryable,
    Map<String, Object> details) {

  /**
   * 依据错误码构造问题详情载体。
   *
   * @param code 错误码，决定类型 URI、错误码字符串与重试标识
   * @param status HTTP 状态码
   * @param detail 对外错误描述
   * @param instance 请求路径
   * @param traceId 链路追踪标识
   * @param details 附加错误详情，可为 null
   * @return 问题详情载体
   */
  public static ProblemDto create(
      ErrorCode code,
      int status,
      String detail,
      String instance,
      String traceId,
      Map<String, Object> details) {
    return new ProblemDto(
        code.getTypeUri(),
        code.getCode(),
        status,
        detail,
        instance,
        code.getCode(),
        traceId,
        code.isRetryable(),
        details);
  }
}
