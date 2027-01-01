package com.wcow.platform.feature.team.constant;

/** 团队邀请邮件常量。 */
public final class TeamInviteMailConstant {

  /** 邀请邮件主题。 */
  public static final String SUBJECT = "你被邀请加入 wcow 团队";

  /** 邀请邮件正文中的链接占位符。 */
  public static final String LINK_PLACEHOLDER = "{{link}}";

  /** 邀请邮件 HTML 正文，正文含 CSS 百分号，禁止改用 String#format。 */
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
      <td style="font-size:20px;font-weight:600;color:#1f2329;padding-bottom:16px;">你被邀请加入 wcow 团队</td>
      </tr>
      <tr>
      <td style="font-size:14px;line-height:24px;color:#4e5969;padding-bottom:24px;">您已被邀请加入 wcow 团队，请点击下方按钮加入团队。</td>
      </tr>
      <tr>
      <td align="center" style="padding:8px 0 32px;">
      <table role="presentation" cellpadding="0" cellspacing="0" border="0" align="center">
      <tr>
      <td align="center" bgcolor="#3370ff" style="border-radius:8px;">
      <a href="{{link}}" target="_blank" style="display:inline-block;min-width:220px;padding:16px 48px;font-size:16px;font-weight:600;line-height:24px;color:#ffffff;text-decoration:none;border-radius:8px;box-sizing:border-box;">点击链接加入团队</a>
      </td>
      </tr>
      </table>
      </td>
      </tr>
      <tr>
      <td style="font-size:13px;line-height:22px;color:#4e5969;padding-bottom:8px;">点击链接完成加入。若按钮无法点击，请复制下方链接到浏览器打开：</td>
      </tr>
      <tr>
      <td style="font-size:13px;line-height:22px;color:#3370ff;word-break:break-all;padding-bottom:24px;">{{link}}</td>
      </tr>
      <tr>
      <td style="font-size:12px;line-height:20px;color:#86909c;border-top:1px solid #e5e6eb;padding-top:16px;">链接将于 24 小时后失效。链接失效后，请联系团队创建者重新邀请。</td>
      </tr>
      </table>
      </td>
      </tr>
      </table>
      </body>
      </html>
      """;

  /** 私有构造，禁止实例化常量类。 */
  private TeamInviteMailConstant() {}
}
