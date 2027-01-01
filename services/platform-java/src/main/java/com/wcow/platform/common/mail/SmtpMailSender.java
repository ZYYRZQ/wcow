package com.wcow.platform.common.mail;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

/**
 * SMTP 邮件发送实现。
 *
 * <p>发件人固定取 {@code spring.mail.username}；配置缺失时启动不失败，调用发送时抛出 502 UPSTREAM_ERROR， 便于本地无 SMTP
 * 账号时正常启动服务。
 */
@Component
public class SmtpMailSender implements IMailSender {

  private static final Logger log = LoggerFactory.getLogger(SmtpMailSender.class);

  /** 邮件发送模板。 */
  private final JavaMailSender mailSender;

  /** 发件人地址，取自 spring.mail.username，可为 null。 */
  private final String from;

  /** 启动阶段是否检测到可用 SMTP 配置。 */
  private final boolean configured;

  /**
   * 构造 SMTP 邮件发送器。
   *
   * @param mailSender Spring 邮件发送模板
   */
  public SmtpMailSender(JavaMailSender mailSender) {
    this.mailSender = mailSender;
    this.from = resolveFrom(mailSender);
    this.configured = validateStartup(mailSender, from);
  }

  /**
   * 发送单封邮件。
   *
   * @param message 邮件内容
   * @throws PlatformException 邮件发送失败时抛出 502 UPSTREAM_ERROR
   */
  @Override
  public void send(MailMessage message) {
    MailMessage normalized = MailMessageValidator.validate(message);
    if (!configured) {
      throw new PlatformException(ErrorCode.UPSTREAM_ERROR, "邮件发送失败");
    }
    try {
      MimeMessage mimeMessage = mailSender.createMimeMessage();
      MimeMessageHelper helper =
          new MimeMessageHelper(mimeMessage, true, StandardCharsets.UTF_8.name());
      helper.setFrom(from);
      helper.setTo(normalized.to().toArray(String[]::new));
      if (!CollectionUtils.isEmpty(normalized.cc())) {
        helper.setCc(normalized.cc().toArray(String[]::new));
      }
      if (!CollectionUtils.isEmpty(normalized.bcc())) {
        helper.setBcc(normalized.bcc().toArray(String[]::new));
      }
      helper.setSubject(normalized.subject());
      helper.setText(normalized.text(), normalized.html());
      mailSender.send(mimeMessage);
    } catch (MailException | MessagingException exception) {
      log.error("邮件发送失败 subject={}", normalized.subject(), exception);
      throw new PlatformException(ErrorCode.UPSTREAM_ERROR, "邮件发送失败");
    }
  }

  /**
   * 解析发件人地址。
   *
   * @param mailSender 邮件发送模板
   * @return 发件人地址，非 JavaMailSenderImpl 或未配置时返回 null
   */
  private static String resolveFrom(JavaMailSender mailSender) {
    return mailSender instanceof JavaMailSenderImpl impl ? impl.getUsername() : null;
  }

  /**
   * 启动阶段校验 SMTP 配置；host 未配置时视为未启用并返回 false，不阻断启动。
   *
   * @param mailSender 邮件发送模板
   * @param from 发件人地址
   * @return true 表示配置完整可用
   */
  private static boolean validateStartup(JavaMailSender mailSender, String from) {
    if (!(mailSender instanceof JavaMailSenderImpl impl)) {
      return false;
    }
    if (!StringUtils.hasText(impl.getHost())) {
      return false;
    }
    int port = impl.getPort();
    if (port < 1 || port > 65535) {
      throw new IllegalStateException("spring.mail.port 非法: " + port);
    }
    requireText(impl.getUsername(), "spring.mail.username");
    requireText(impl.getPassword(), "spring.mail.password");
    requireText(from, "spring.mail.username");
    return true;
  }

  /**
   * 校验配置值非空白。
   *
   * @param value 配置值
   * @param name 配置键名
   */
  private static void requireText(String value, String name) {
    if (!StringUtils.hasText(value)) {
      throw new IllegalStateException("邮件配置缺失: " + name);
    }
  }
}
