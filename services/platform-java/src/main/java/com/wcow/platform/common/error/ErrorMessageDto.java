package com.wcow.platform.common.error;

/**
 * HTTP 错误响应载体。
 *
 * <p>对应 contracts/common/error-message.schema.json，仅包含面向调用方的错误消息， 响应媒体类型固定为 {@code
 * application/json}。
 *
 * @param message 面向调用方的错误消息
 */
public record ErrorMessageDto(String message) {}
