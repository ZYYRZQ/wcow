package com.wcow.platform.common.error;

import java.util.Map;

/**
 * 统一错误响应载体。
 *
 * @param code 错误码字符串，取值来自 {@link ErrorCode#getCode()}
 * @param message 面向调用方的错误描述
 * @param traceId 链路追踪标识
 * @param retryable 是否允许调用方重试
 * @param details 附加错误详情，可为 null
 */
public record ErrorDto(
    String code, String message, String traceId, boolean retryable, Map<String, Object> details) {}
