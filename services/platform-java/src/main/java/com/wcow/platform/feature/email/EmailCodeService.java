package com.wcow.platform.feature.email;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.common.mail.IMailSender;
import com.wcow.platform.common.mail.MailMessage;
import com.wcow.platform.common.util.DigestUtil;
import com.wcow.platform.common.util.RedisUtil;
import com.wcow.platform.feature.email.api.EmailCodeRules;
import com.wcow.platform.feature.email.api.EmailCodeScene;
import com.wcow.platform.feature.email.api.IEmailCodeService;
import com.wcow.platform.feature.email.constant.EmailCodeConstant;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 邮箱验证码服务实现。
 *
 * <p>只负责发码与校验，验证码 6 位数字、5 分钟有效，key 使用邮箱 SHA-256 摘要避免明文邮箱落 Redis； 同一场景上次验证码剩余有效期不小于 4 分钟时拒绝重发。
 */
@Service
public class EmailCodeService implements IEmailCodeService {

  private static final Logger log = LoggerFactory.getLogger(EmailCodeService.class);

  /** Redis 访问工具。 */
  private final RedisUtil redisUtil;

  /** 邮件发送端口。 */
  private final IMailSender mailSender;

  /**
   * 构造邮箱验证码服务。
   *
   * @param redisUtil Redis 访问工具
   * @param mailSender 邮件发送端口
   */
  public EmailCodeService(RedisUtil redisUtil, IMailSender mailSender) {
    this.redisUtil = redisUtil;
    this.mailSender = mailSender;
  }

  /**
   * 发送验证码。
   *
   * @param email 邮箱
   * @param scene 验证码场景
   * @throws PlatformException 邮箱非法 400、发送过于频繁 429、邮件发送失败 502
   */
  @Override
  public void send(String email, EmailCodeScene scene) {
    String normalized = EmailCodeRules.normalizeEmail(email);
    ensureNotRepeated(normalized, scene);
    String code =
        String.format(
            "%0" + EmailCodeRules.CODE_LENGTH + "d",
            ThreadLocalRandom.current().nextInt(pow(EmailCodeRules.CODE_LENGTH)));
    String key = key(normalized, code, scene);
    redisUtil.set(key, Long.toString(System.currentTimeMillis()), EmailCodeConstant.CODE_TTL);
    try {
      mailSender.send(
          new MailMessage(
              List.of(normalized),
              List.of(),
              List.of(),
              EmailCodeConstant.SUBJECT,
              EmailCodeConstant.HTML_TEMPLATE.replace(EmailCodeConstant.CODE_PLACEHOLDER, code),
              true));
    } catch (PlatformException exception) {
      // 邮件未送达时回滚验证码，避免残留可用码并允许立即重试
      try {
        redisUtil.delete(key);
      } catch (RuntimeException deleteException) {
        log.error("发送邮箱验证码失败：删除验证码失败 email={} scene={}", normalized, scene, deleteException);
      }
      throw new PlatformException(ErrorCode.UPSTREAM_ERROR, "邮件发送失败");
    }
  }

  /**
   * 校验验证码，成功即删除。
   *
   * @param email 邮箱
   * @param code 验证码
   * @param scene 验证码场景
   * @return true 表示校验通过且本次请求消费成功
   */
  @Override
  public boolean verify(String email, String code, EmailCodeScene scene) {
    if (!StringUtils.hasText(email) || !StringUtils.hasText(code)) {
      return false;
    }
    String normalized = email.strip().toLowerCase(Locale.ROOT);
    String key = key(normalized, code.strip(), scene);
    if (!redisUtil.hasKey(key)) {
      return false;
    }
    // DEL 返回是否真正删除，删除失败说明已被并发请求先一步消费
    return redisUtil.delete(key);
  }

  /**
   * 检查重发间隔，上次验证码剩余有效期不小于阈值时拒绝重发。
   *
   * @param email 规范化邮箱
   * @param scene 验证码场景
   */
  private void ensureNotRepeated(String email, EmailCodeScene scene) {
    String pattern = EmailCodeConstant.keyPrefix(scene) + DigestUtil.sha256Hex(email) + ":*";
    for (String key : redisUtil.scan(pattern)) {
      if (redisUtil.getExpireSeconds(key) >= EmailCodeConstant.RESEND_REMAINING_TTL.toSeconds()) {
        throw new PlatformException(ErrorCode.RATE_LIMITED, "邮箱验证码发送过于频繁");
      }
    }
  }

  /**
   * 构造验证码 Redis key。
   *
   * @param email 规范化邮箱
   * @param code 验证码
   * @param scene 验证码场景
   * @return Redis key
   */
  private static String key(String email, String code, EmailCodeScene scene) {
    return EmailCodeConstant.keyPrefix(scene) + DigestUtil.sha256Hex(email) + ":" + code;
  }

  /**
   * 计算 10 的指定次幂。
   *
   * @param length 指数
   * @return 10 的 length 次方
   */
  private static int pow(int length) {
    int value = 1;
    for (int index = 0; index < length; index++) {
      value *= 10;
    }
    return value;
  }
}
