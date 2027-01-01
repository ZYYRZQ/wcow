package com.wcow.platform.feature.user.constant;

/** 用户注册祝贺邮件常量。 */
public final class UserCongratulationConstant {

  /** 注册祝贺邮件主题。 */
  public static final String SUBJECT = "欢迎加入 wcow";

  /** 注册祝贺邮件正文中的用户名占位符。 */
  public static final String ACCOUNT_PLACEHOLDER = "{{username}}";

  /** 注册祝贺邮件 HTML 正文，正文含 CSS 百分号，禁止改用 String#format。 */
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
      <td style="font-size:20px;font-weight:600;color:#1f2329;padding-bottom:16px;">欢迎加入 wcow</td>
      </tr>
      <tr>
      <td style="font-size:14px;line-height:24px;color:#4e5969;padding-bottom:12px;">尊敬的 {{username}}：</td>
      </tr>
      <tr>
      <td style="font-size:14px;line-height:24px;color:#4e5969;padding-bottom:24px;">您的 wcow 平台账号已注册成功，现在可以登录平台开始使用。</td>
      </tr>
      <tr>
      <td style="font-size:13px;line-height:22px;color:#4e5969;padding-bottom:8px;">如非本人操作，请及时联系平台管理员。</td>
      </tr>
      <tr>
      <td style="font-size:12px;line-height:20px;color:#86909c;border-top:1px solid #e5e6eb;padding-top:16px;">本邮件由系统自动发送，请勿直接回复。</td>
      </tr>
      </table>
      </td>
      </tr>
      </table>
      </body>
      </html>
      """;

  /** 私有构造，禁止实例化常量类。 */
  private UserCongratulationConstant() {}
}
