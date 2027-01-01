package com.wcow.platform.common.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 摘要计算工具。
 *
 * <p>提供 SHA-256 十六进制摘要，用于 Redis key 中的邮箱摘要段，避免 key 出现明文邮箱。
 */
public final class DigestUtil {

  /** 私有构造，禁止实例化工具类。 */
  private DigestUtil() {}

  /**
   * 计算字符串的 SHA-256 摘要。
   *
   * @param value 原始字符串，按 UTF-8 编码计算
   * @return 64 位小写十六进制摘要
   */
  public static String sha256Hex(String value) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(bytes);
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 不可用", exception);
    }
  }
}
