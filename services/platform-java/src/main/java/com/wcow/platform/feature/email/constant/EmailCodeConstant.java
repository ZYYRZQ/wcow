package com.wcow.platform.feature.email.constant;

import com.wcow.platform.feature.email.api.EmailCodeScene;
import java.time.Duration;

/** 邮箱验证码常量。 */
public final class EmailCodeConstant {

  /** 注册场景验证码 key 前缀。 */
  public static final String REGISTER_KEY_PREFIX = "wcow:email:register:code:";

  /** 密码重置场景验证码 key 前缀。 */
  public static final String PASSWORD_RESET_KEY_PREFIX = "wcow:email:password-reset:code:";

  /** 验证码有效期 5 分钟。 */
  public static final Duration CODE_TTL = Duration.ofMinutes(5);

  /** 重发间隔阈值：上次验证码剩余有效期不小于 4 分钟时拒绝重发。 */
  public static final Duration RESEND_REMAINING_TTL = Duration.ofMinutes(4);

  /** 验证码邮件主题。 */
  public static final String SUBJECT = "wcow 平台邮箱验证码";

  /** 验证码邮件正文中的验证码占位符。 */
  public static final String CODE_PLACEHOLDER = "{{code}}";

  /** 验证码邮件 HTML 正文，正文含 CSS 百分号，禁止改用 String#format。 */
  public static final String HTML_TEMPLATE =
      """
      <!DOCTYPE html>
      <html lang="zh-CN">
      <body style="margin:0;padding:0;background-color:#f5f6f8;font-family:-apple-system,BlinkMacSystemFont,'PingFang SC','Microsoft YaHei',Arial,sans-serif;">
      <table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="background-color:#f5f6f8;padding:32px 0;">
      <tr>
      <td align="center">
      <table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="max-width:520px;background-color:#ffffff;border-radius:12px;padding:40px 32px;">
      <tr>
      <td style="font-size:20px;font-weight:600;color:#1f2329;padding-bottom:16px;">wcow 平台邮箱验证码</td>
      </tr>
      <tr>
      <td style="font-size:14px;line-height:24px;color:#4e5969;padding-bottom:24px;">您正在验证邮箱，请输入下方验证码完成操作。</td>
      </tr>
      <tr>
      <td align="center" style="padding-bottom:24px;">
      <span style="display:inline-block;padding:16px 32px;background-color:#f2f3f5;border-radius:8px;font-size:32px;font-weight:600;letter-spacing:8px;color:#1f2329;">{{code}}</span>
      </td>
      </tr>
      <tr>
      <td style="font-size:13px;line-height:22px;color:#4e5969;padding-bottom:8px;">验证码 5 分钟内有效，请勿泄露给他人。</td>
      </tr>
      <tr>
      <td style="font-size:12px;line-height:20px;color:#86909c;border-top:1px solid #e5e6eb;padding-top:16px;">若非本人操作，请忽略本邮件。</td>
      </tr>
      </table>
      </td>
      </tr>
      </table>
      </body>
      </html>
      """;

  /** 私有构造，禁止实例化常量类。 */
  private EmailCodeConstant() {}

  /**
   * 获取场景对应的 Redis key 前缀。
   *
   * @param scene 验证码场景
   * @return key 前缀
   */
  public static String keyPrefix(EmailCodeScene scene) {
    return switch (scene) {
      case REGISTER -> REGISTER_KEY_PREFIX;
      case PASSWORD_RESET -> PASSWORD_RESET_KEY_PREFIX;
    };
  }
}
