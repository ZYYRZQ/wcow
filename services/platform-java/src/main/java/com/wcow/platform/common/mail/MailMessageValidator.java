package com.wcow.platform.common.mail;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

/**
 * 邮件内容校验器。
 *
 * <p>校验失败统一抛出 {@link IllegalArgumentException}；地址会去除首尾空白后返回规范化结果。
 */
final class MailMessageValidator {

  /** 单组收件人数量上限。 */
  static final int MAX_RECIPIENTS = 50;

  /** 主题长度上限，单位字符。 */
  static final int MAX_SUBJECT_LENGTH = 200;

  /** 正文大小上限，单位字节，1 MiB。 */
  static final int MAX_TEXT_BYTES = 1024 * 1024;

  /** 私有构造，禁止实例化工具类。 */
  private MailMessageValidator() {}

  /**
   * 校验并返回地址去除首尾空白后的邮件内容。
   *
   * @param message 原始邮件内容
   * @return 规范化后的邮件内容
   */
  static MailMessage validate(MailMessage message) {
    if (message == null) {
      throw new IllegalArgumentException("邮件内容不能为空");
    }
    List<String> to = addresses(message.to(), "收件人", true);
    List<String> cc = addresses(message.cc(), "抄送", false);
    List<String> bcc = addresses(message.bcc(), "密送", false);
    String subject = subject(message.subject());
    String text = text(message.text());
    return new MailMessage(to, cc, bcc, subject, text, message.html());
  }

  /**
   * 校验一组地址。
   *
   * @param values 地址列表
   * @param field 字段中文名
   * @param required 是否必填
   * @return 规范化后的地址列表
   */
  private static List<String> addresses(List<String> values, String field, boolean required) {
    if (CollectionUtils.isEmpty(values)) {
      if (required) {
        throw new IllegalArgumentException(field + "不能为空");
      }
      return List.of();
    }
    if (values.size() > MAX_RECIPIENTS) {
      throw new IllegalArgumentException(field + "数量不能超过 " + MAX_RECIPIENTS);
    }
    List<String> result = new ArrayList<>(values.size());
    for (String value : values) {
      if (!StringUtils.hasText(value)) {
        throw new IllegalArgumentException(field + "地址不能为空");
      }
      result.add(address(value, field));
    }
    return List.copyOf(result);
  }

  /**
   * 校验单个邮箱地址。
   *
   * @param raw 原始地址
   * @param field 字段中文名
   * @return 去空白后的地址
   */
  private static String address(String raw, String field) {
    String value = raw.strip();
    if (!StringUtils.hasText(value)
        || value.indexOf(',') >= 0
        || value.indexOf(';') >= 0
        || value.chars().anyMatch(Character::isWhitespace)) {
      throw new IllegalArgumentException(field + "地址不合法: " + raw);
    }
    try {
      InternetAddress address = new InternetAddress(value, true);
      address.validate();
      String parsed = address.getAddress();
      if (!StringUtils.hasText(parsed) || parsed.indexOf('@') < 0) {
        throw new IllegalArgumentException(field + "地址不合法: " + value);
      }
    } catch (AddressException exception) {
      throw new IllegalArgumentException(field + "地址不合法: " + value, exception);
    }
    return value;
  }

  /**
   * 校验主题。
   *
   * @param subject 主题
   * @return 原主题
   */
  private static String subject(String subject) {
    if (!StringUtils.hasText(subject)) {
      throw new IllegalArgumentException("邮件主题不能为空");
    }
    if (subject.length() > MAX_SUBJECT_LENGTH) {
      throw new IllegalArgumentException("邮件主题不能超过 " + MAX_SUBJECT_LENGTH + " 个字符");
    }
    if (subject.indexOf('\r') >= 0 || subject.indexOf('\n') >= 0) {
      throw new IllegalArgumentException("邮件主题不能包含换行符");
    }
    return subject;
  }

  /**
   * 校验正文。
   *
   * @param text 正文
   * @return 原正文
   */
  private static String text(String text) {
    if (!StringUtils.hasText(text)) {
      throw new IllegalArgumentException("邮件正文不能为空");
    }
    if (text.getBytes(StandardCharsets.UTF_8).length > MAX_TEXT_BYTES) {
      throw new IllegalArgumentException("邮件正文不能超过 1 MiB");
    }
    return text;
  }
}
