package com.wcow.platform.common.mail;

/**
 * 邮件发送端口。
 *
 * <p>业务模块只依赖本接口，具体 SMTP 实现由 {@link SmtpMailSender} 提供。
 */
public interface IMailSender {

  /**
   * 发送单封邮件。
   *
   * @param message 邮件内容
   */
  void send(MailMessage message);
}
