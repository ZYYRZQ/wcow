package com.wcow.platform.common.util;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.regex.Pattern;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.util.StringUtils;

/**
 * BCrypt 密码哈希工具。
 *
 * <p>无状态且不依赖 Spring 容器，只暴露 {@link #encode(String)} 与 {@link #matches(String, String)}； 明文上限按 UTF-8
 * 字节数严格控制为 72，超出直接拒绝而不截断，避免不同明文截断后碰撞。
 */
public final class BcryptUtil {

  /** BCrypt 计算强度，12 为单次约数百毫秒的安全与性能平衡值。 */
  private static final int STRENGTH = 12;

  /** BCrypt 明文上限，单位为 UTF-8 字节数。 */
  private static final int MAX_RAW_BYTES = 72;

  /** 合法 hash 格式：$2a$/$2b$/$2y$ + 10~15 强度 + 53 位 BCrypt base64 字符。 */
  private static final Pattern ENCODED_PATTERN =
      Pattern.compile("^\\$2[aby]\\$(1[0-5])\\$[./A-Za-z0-9]{53}$");

  /** 全局复用的 BCrypt 编码器，内部使用安全随机盐。 */
  private static final BCryptPasswordEncoder ENCODER =
      new BCryptPasswordEncoder(STRENGTH, new SecureRandom());

  /** 私有构造，禁止实例化工具类。 */
  private BcryptUtil() {}

  /**
   * 计算明文密码的 BCrypt 哈希。
   *
   * @param raw 明文密码
   * @return 60 位 BCrypt 哈希字符串
   * @throws IllegalArgumentException 明文为空、空白或 UTF-8 字节数超过 72
   */
  public static String encode(String raw) {
    if (!StringUtils.hasText(raw)) {
      throw new IllegalArgumentException("明文不能为空");
    }
    if (exceedsLimit(raw)) {
      throw new IllegalArgumentException("明文不能超过 " + MAX_RAW_BYTES + " 字节");
    }
    return ENCODER.encode(raw);
  }

  /**
   * 校验明文密码与 BCrypt 哈希是否匹配。
   *
   * @param raw 明文密码
   * @param encoded 已存储的哈希
   * @return 是否匹配；入参为空、哈希格式非法或明文超限时返回 false，不抛异常
   */
  public static boolean matches(String raw, String encoded) {
    if (!StringUtils.hasLength(raw) || encoded == null) {
      return false;
    }
    if (!ENCODED_PATTERN.matcher(encoded).matches()) {
      return false;
    }
    if (exceedsLimit(raw)) {
      return false;
    }
    return ENCODER.matches(raw, encoded);
  }

  /**
   * 判断明文 UTF-8 字节数是否超过上限。
   *
   * @param raw 明文
   * @return 是否超过 72 字节
   */
  private static boolean exceedsLimit(String raw) {
    return raw.getBytes(StandardCharsets.UTF_8).length > MAX_RAW_BYTES;
  }
}
