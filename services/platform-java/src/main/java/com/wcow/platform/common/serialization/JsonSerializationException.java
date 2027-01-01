package com.wcow.platform.common.serialization;

/**
 * JSON 序列化或反序列化失败异常。
 *
 * <p>由 {@link JsonSerializer} 统一抛出，调用方按运行时异常处理。
 */
public class JsonSerializationException extends RuntimeException {

  /**
   * 构造 JSON 序列化异常。
   *
   * @param message 异常消息
   * @param cause 原始异常
   */
  public JsonSerializationException(String message, Throwable cause) {
    super(message, cause);
  }
}
