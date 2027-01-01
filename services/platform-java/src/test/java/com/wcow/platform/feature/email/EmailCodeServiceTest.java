package com.wcow.platform.feature.email;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.common.mail.IMailSender;
import com.wcow.platform.common.mail.MailMessage;
import com.wcow.platform.common.util.DigestUtil;
import com.wcow.platform.common.util.RedisUtil;
import com.wcow.platform.feature.email.api.EmailCodeScene;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

/**
 * {@link EmailCodeService} 的单元测试。
 *
 * <p>覆盖邮箱规范化与发码、非法邮箱、重发间隔限制、SMTP 失败回滚、验证码一次性校验与错误验证码。
 */
class EmailCodeServiceTest {

  /** Redis 工具 mock。 */
  private RedisUtil redisUtil;

  /** 邮件发送端口 mock。 */
  private IMailSender mailSender;

  /** 被测邮箱验证码服务。 */
  private EmailCodeService service;

  /** 初始化公共测试依赖。 */
  @BeforeEach
  void setUp() {
    redisUtil = Mockito.mock(RedisUtil.class);
    mailSender = Mockito.mock(IMailSender.class);
    service = new EmailCodeService(redisUtil, mailSender);
    Mockito.when(redisUtil.scan(Mockito.anyString())).thenReturn(Set.of());
  }

  /** T1：发送前邮箱去空白转小写，邮件收件人使用规范化邮箱，验证码 key TTL 5 分钟。 */
  @Test
  void sendNormalizesEmailAndDeliversCode() {
    service.send(" A@B.COM ", EmailCodeScene.REGISTER);
    ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
    Mockito.verify(redisUtil)
        .set(keyCaptor.capture(), Mockito.anyString(), Mockito.eq(Duration.ofMinutes(5)));
    String key = keyCaptor.getValue();
    Assertions.assertTrue(
        key.startsWith("wcow:email:register:code:" + DigestUtil.sha256Hex("a@b.com") + ":"));
    String code = key.substring(key.lastIndexOf(':') + 1);
    Assertions.assertEquals(6, code.length());
    Assertions.assertTrue(code.matches("^[0-9]{6}$"));
    ArgumentCaptor<MailMessage> mailCaptor = ArgumentCaptor.forClass(MailMessage.class);
    Mockito.verify(mailSender).send(mailCaptor.capture());
    Assertions.assertEquals(List.of("a@b.com"), mailCaptor.getValue().to());
    Assertions.assertEquals("wcow 平台邮箱验证码", mailCaptor.getValue().subject());
    Assertions.assertTrue(mailCaptor.getValue().text().contains(code));
  }

  /** T2：非法邮箱返回 400 邮箱格式非法。 */
  @Test
  void sendWithInvalidEmailReturnsInvalidArgument() {
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class, () -> service.send("a@@b", EmailCodeScene.REGISTER));
    Assertions.assertEquals(ErrorCode.INVALID_ARGUMENT, exception.getCode());
    Assertions.assertEquals("邮箱格式非法", exception.getMessage());
    Mockito.verifyNoInteractions(mailSender);
  }

  /** T3：同场景验证码剩余 TTL 300 秒时拒绝重发返回 429。 */
  @Test
  void sendWithinResendIntervalReturnsRateLimited() {
    String existing = "wcow:email:register:code:" + DigestUtil.sha256Hex("a@b.com") + ":123456";
    Mockito.when(redisUtil.scan(Mockito.anyString())).thenReturn(Set.of(existing));
    Mockito.when(redisUtil.getExpireSeconds(existing)).thenReturn(300L);
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class, () -> service.send("a@b.com", EmailCodeScene.REGISTER));
    Assertions.assertEquals(ErrorCode.RATE_LIMITED, exception.getCode());
    Assertions.assertEquals("邮箱验证码发送过于频繁", exception.getMessage());
    Mockito.verifyNoInteractions(mailSender);
  }

  /** T4：同场景验证码剩余 TTL 100 秒时允许发送新码。 */
  @Test
  void sendWhenRemainingTtlBelowThresholdDeliversNewCode() {
    String existing = "wcow:email:register:code:" + DigestUtil.sha256Hex("a@b.com") + ":123456";
    Mockito.when(redisUtil.scan(Mockito.anyString())).thenReturn(Set.of(existing));
    Mockito.when(redisUtil.getExpireSeconds(existing)).thenReturn(100L);
    service.send("a@b.com", EmailCodeScene.REGISTER);
    Mockito.verify(redisUtil)
        .set(Mockito.anyString(), Mockito.anyString(), Mockito.eq(Duration.ofMinutes(5)));
    Mockito.verify(mailSender).send(Mockito.any(MailMessage.class));
  }

  /** T5：SMTP 发送失败删除验证码 key 并抛出 502。 */
  @Test
  void sendMailFailureDeletesCodeAndThrowsUpstreamError() {
    Mockito.doThrow(new PlatformException(ErrorCode.UPSTREAM_ERROR, "邮件发送失败"))
        .when(mailSender)
        .send(Mockito.any(MailMessage.class));
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class, () -> service.send("a@b.com", EmailCodeScene.REGISTER));
    Assertions.assertEquals(ErrorCode.UPSTREAM_ERROR, exception.getCode());
    ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
    Mockito.verify(redisUtil)
        .set(keyCaptor.capture(), Mockito.anyString(), Mockito.eq(Duration.ofMinutes(5)));
    Mockito.verify(redisUtil).delete(keyCaptor.getValue());
  }

  /** T6：正确验证码校验成功并删除 key。 */
  @Test
  void verifyCorrectCodeReturnsTrueAndDeletesKey() {
    Mockito.when(redisUtil.hasKey(Mockito.anyString())).thenReturn(true);
    Mockito.when(redisUtil.delete(Mockito.anyString())).thenReturn(true);
    Assertions.assertTrue(service.verify("a@b.com", "123456", EmailCodeScene.REGISTER));
    Mockito.verify(redisUtil).delete(Mockito.anyString());
  }

  /** T7：同一验证码第二次校验返回 false。 */
  @Test
  void verifyConsumedCodeReturnsFalse() {
    Mockito.when(redisUtil.hasKey(Mockito.anyString())).thenReturn(true);
    Mockito.when(redisUtil.delete(Mockito.anyString())).thenReturn(true, false);
    Assertions.assertTrue(service.verify("a@b.com", "123456", EmailCodeScene.REGISTER));
    Assertions.assertFalse(service.verify("a@b.com", "123456", EmailCodeScene.REGISTER));
  }

  /** T8：错误验证码返回 false。 */
  @Test
  void verifyWrongCodeReturnsFalse() {
    Mockito.when(redisUtil.hasKey(Mockito.anyString())).thenReturn(false);
    Assertions.assertFalse(service.verify("a@b.com", "000000", EmailCodeScene.REGISTER));
  }
}
