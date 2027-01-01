package com.wcow.platform.feature.email.api;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.util.StringUtils;

/** 邮箱验证码规则常量与邮箱规范化工具。 */
public final class EmailCodeRules {

  /** 验证码长度，固定 6 位数字。 */
  public static final int CODE_LENGTH = 6;

  /** 邮箱最大长度。 */
  private static final int EMAIL_MAX_LENGTH = 254;

  /** 邮箱格式校验正则。 */
  private static final Pattern EMAIL_PATTERN = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");

  /** 私有构造，禁止实例化常量类。 */
  private EmailCodeRules() {}

  /**
   * 校验并规范化邮箱，去空白并转小写。
   *
   * @param email 原始邮箱
   * @return 规范化邮箱
   * @throws PlatformException 邮箱为空或格式非法 400
   */
  public static String normalizeEmail(String email) {
    if (!StringUtils.hasText(email)) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "邮箱格式非法");
    }
    String normalized = email.strip().toLowerCase(Locale.ROOT);
    if (normalized.length() > EMAIL_MAX_LENGTH || !EMAIL_PATTERN.matcher(normalized).matches()) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "邮箱格式非法");
    }
    return normalized;
  }
}
