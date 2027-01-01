package com.wcow.platform.feature.auth;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.common.mail.IMailSender;
import com.wcow.platform.common.mail.MailMessage;
import com.wcow.platform.common.serialization.JsonSerializer;
import com.wcow.platform.common.util.BcryptUtil;
import com.wcow.platform.common.util.RedisUtil;
import com.wcow.platform.feature.audit.api.IAuditLogService;
import com.wcow.platform.feature.auth.dto.PasswordChangeDto;
import com.wcow.platform.feature.auth.dto.PasswordResetCreateDto;
import com.wcow.platform.feature.auth.dto.TokenPairDto;
import com.wcow.platform.feature.email.api.EmailCodeScene;
import com.wcow.platform.feature.email.api.IEmailCodeService;
import com.wcow.platform.feature.user.api.IUserService;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import reactor.core.publisher.Mono;

/**
 * {@link PasswordResetService} 的单元测试。
 *
 * <p>覆盖忘记密码与修改密码成功流程、邮箱不存在与越权邮箱 404、验证码错误与重复消费、密码长度非法、旧令牌失效与通知邮件失败不回滚。
 */
class PasswordResetServiceTest {

  /** 测试用 access 密钥。 */
  private static final String ACCESS_SECRET = "0123456789abcdef0123456789abcdef-access";

  /** 测试用 refresh 密钥。 */
  private static final String REFRESH_SECRET = "abcdef0123456789abcdef0123456789-refresh";

  /** 用户服务 mock。 */
  private IUserService userService;

  /** 邮箱验证码服务 mock。 */
  private IEmailCodeService emailCodeService;

  /** 会话服务 mock。 */
  private SessionService sessionService;

  /** 审计日志服务 mock。 */
  private IAuditLogService auditLogService;

  /** 邮件发送端口 mock。 */
  private IMailSender mailSender;

  /** 被测密码重置服务。 */
  private PasswordResetService service;

  /** 初始化公共测试依赖。 */
  @BeforeEach
  void setUp() {
    userService = Mockito.mock(IUserService.class);
    emailCodeService = Mockito.mock(IEmailCodeService.class);
    sessionService = Mockito.mock(SessionService.class);
    auditLogService = Mockito.mock(IAuditLogService.class);
    mailSender = Mockito.mock(IMailSender.class);
    Mockito.when(sessionService.invalidateUser(Mockito.anyLong())).thenReturn(Mono.empty());
    JsonSerializer jsonSerializer = JsonSerializer.create(JsonSerializer.defaultMapper());
    service =
        new PasswordResetService(
            userService,
            emailCodeService,
            sessionService,
            auditLogService,
            mailSender,
            jsonSerializer);
  }

  /** T1/T11：正确邮箱验证码重置成功，更新密码哈希、两次推进版本、写审计并发送通知邮件。 */
  @Test
  void resetUpdatesPasswordAndRecordsAudit() {
    Mockito.when(userService.findIdByEmail("a@b.com")).thenReturn(5L);
    Mockito.when(emailCodeService.verify("a@b.com", "123456", EmailCodeScene.PASSWORD_RESET))
        .thenReturn(true);
    service.reset(new PasswordResetCreateDto(" A@B.COM ", "123456", "newpassword"), "trace-1");
    ArgumentCaptor<String> hashCaptor = ArgumentCaptor.forClass(String.class);
    Mockito.verify(userService).updatePassword(Mockito.eq(5L), hashCaptor.capture());
    Assertions.assertTrue(BcryptUtil.matches("newpassword", hashCaptor.getValue()));
    Mockito.verify(sessionService, Mockito.times(2)).invalidateUser(5L);
    ArgumentCaptor<String> detailCaptor = ArgumentCaptor.forClass(String.class);
    Mockito.verify(auditLogService)
        .record(
            Mockito.eq(5L),
            Mockito.eq("auth.password-reset"),
            Mockito.eq(0),
            detailCaptor.capture(),
            Mockito.eq("trace-1"));
    Assertions.assertTrue(detailCaptor.getValue().contains("a@b.com"));
    ArgumentCaptor<MailMessage> mailCaptor = ArgumentCaptor.forClass(MailMessage.class);
    Mockito.verify(mailSender).send(mailCaptor.capture());
    Assertions.assertEquals("a@b.com", mailCaptor.getValue().to().get(0));
    Assertions.assertEquals("wcow 平台密码重置通知", mailCaptor.getValue().subject());
  }

  /** T2：邮箱不存在返回 404。 */
  @Test
  void resetWithMissingEmailReturnsNotFound() {
    Mockito.when(userService.findIdByEmail("a@b.com")).thenReturn(null);
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class,
            () ->
                service.reset(
                    new PasswordResetCreateDto("a@b.com", "123456", "newpassword"), "trace"));
    Assertions.assertEquals(ErrorCode.NOT_FOUND, exception.getCode());
    Assertions.assertEquals("用户不存在", exception.getMessage());
    Mockito.verify(userService, Mockito.never())
        .updatePassword(Mockito.anyLong(), Mockito.anyString());
  }

  /** T3：验证码错误返回 400 且密码未更新。 */
  @Test
  void resetWithWrongCodeReturnsInvalidArgument() {
    Mockito.when(userService.findIdByEmail("a@b.com")).thenReturn(5L);
    Mockito.when(emailCodeService.verify("a@b.com", "000000", EmailCodeScene.PASSWORD_RESET))
        .thenReturn(false);
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class,
            () ->
                service.reset(
                    new PasswordResetCreateDto("a@b.com", "000000", "newpassword"), "trace"));
    Assertions.assertEquals(ErrorCode.INVALID_ARGUMENT, exception.getCode());
    Assertions.assertEquals("验证码错误", exception.getMessage());
    Mockito.verify(userService, Mockito.never())
        .updatePassword(Mockito.anyLong(), Mockito.anyString());
  }

  /** T4：同一验证码第二次重置返回 400。 */
  @Test
  void resetWithConsumedCodeReturnsInvalidArgument() {
    Mockito.when(userService.findIdByEmail("a@b.com")).thenReturn(5L);
    Mockito.when(emailCodeService.verify("a@b.com", "123456", EmailCodeScene.PASSWORD_RESET))
        .thenReturn(true, false);
    service.reset(new PasswordResetCreateDto("a@b.com", "123456", "newpassword"), "trace");
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class,
            () ->
                service.reset(
                    new PasswordResetCreateDto("a@b.com", "123456", "newpassword"), "trace"));
    Assertions.assertEquals(ErrorCode.INVALID_ARGUMENT, exception.getCode());
    Assertions.assertEquals("验证码错误", exception.getMessage());
  }

  /** T5/T6：重置后旧 access 与旧 refresh 令牌立即失效。 */
  @Test
  void resetInvalidatesOldAccessAndRefreshTokens() {
    JwtProperties properties = new JwtProperties();
    properties.getAccess().setSecret(ACCESS_SECRET);
    properties.getAccess().setTtl(3600);
    properties.getRefresh().setSecret(REFRESH_SECRET);
    properties.getRefresh().setTtl(604800);
    JwtUtil jwtUtil = new JwtUtil(properties);
    Map<String, String> store = new ConcurrentHashMap<>();
    RedisUtil redisUtil = Mockito.mock(RedisUtil.class);
    Mockito.when(redisUtil.get(Mockito.anyString()))
        .thenAnswer(invocation -> store.get(invocation.getArgument(0)));
    Mockito.doAnswer(
            invocation -> {
              store.put(invocation.getArgument(0), invocation.getArgument(1));
              return null;
            })
        .when(redisUtil)
        .set(Mockito.anyString(), Mockito.anyString(), Mockito.any(Duration.class));
    SessionService realSessionService = new SessionService(jwtUtil, properties, redisUtil);
    TokenPairDto old = realSessionService.generate(5L).block();
    Assertions.assertNotNull(old);
    Mockito.when(userService.findIdByEmail("a@b.com")).thenReturn(5L);
    Mockito.when(emailCodeService.verify("a@b.com", "123456", EmailCodeScene.PASSWORD_RESET))
        .thenReturn(true);
    PasswordResetService realService =
        new PasswordResetService(
            userService,
            emailCodeService,
            realSessionService,
            auditLogService,
            mailSender,
            JsonSerializer.create(JsonSerializer.defaultMapper()));
    realService.reset(new PasswordResetCreateDto("a@b.com", "123456", "newpassword"), "trace");
    PlatformException accessError =
        Assertions.assertThrows(
            PlatformException.class, () -> realSessionService.auth(old.accessToken()).block());
    Assertions.assertEquals(ErrorCode.LOGIN_EXPIRED, accessError.getCode());
    Assertions.assertEquals("登录过期", accessError.getMessage());
    PlatformException refreshError =
        Assertions.assertThrows(
            PlatformException.class, () -> realSessionService.refresh(old.refreshToken()).block());
    Assertions.assertEquals(ErrorCode.LOGIN_EXPIRED, refreshError.getCode());
    Assertions.assertEquals("登录过期", refreshError.getMessage());
  }

  /** T7：通知邮件失败抛出 502，密码已更新且旧令牌已失效。 */
  @Test
  void resetMailFailureThrowsUpstreamErrorWithoutRollback() {
    Mockito.when(userService.findIdByEmail("a@b.com")).thenReturn(5L);
    Mockito.when(emailCodeService.verify("a@b.com", "123456", EmailCodeScene.PASSWORD_RESET))
        .thenReturn(true);
    Mockito.doThrow(new PlatformException(ErrorCode.UPSTREAM_ERROR, "邮件发送失败"))
        .when(mailSender)
        .send(Mockito.any(MailMessage.class));
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class,
            () ->
                service.reset(
                    new PasswordResetCreateDto("a@b.com", "123456", "newpassword"), "trace"));
    Assertions.assertEquals(ErrorCode.UPSTREAM_ERROR, exception.getCode());
    Mockito.verify(userService).updatePassword(Mockito.eq(5L), Mockito.anyString());
    Mockito.verify(sessionService, Mockito.times(2)).invalidateUser(5L);
  }

  /** T8：密码 73 字节返回 400 密码长度非法。 */
  @Test
  void resetWithTooLongPasswordReturnsInvalidArgument() {
    Mockito.when(userService.findIdByEmail("a@b.com")).thenReturn(5L);
    Mockito.when(emailCodeService.verify("a@b.com", "123456", EmailCodeScene.PASSWORD_RESET))
        .thenReturn(true);
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class,
            () ->
                service.reset(
                    new PasswordResetCreateDto("a@b.com", "123456", "a".repeat(73)), "trace"));
    Assertions.assertEquals(ErrorCode.INVALID_ARGUMENT, exception.getCode());
    Assertions.assertEquals("密码长度非法", exception.getMessage());
    Mockito.verify(userService, Mockito.never())
        .updatePassword(Mockito.anyLong(), Mockito.anyString());
  }

  /** 修改密码成功：更新当前用户密码、两次推进版本、写 auth.password-change 审计并发送通知邮件。 */
  @Test
  void changeUpdatesPasswordAndRecordsAudit() {
    Mockito.when(userService.findIdByEmail("a@b.com")).thenReturn(5L);
    Mockito.when(emailCodeService.verify("a@b.com", "123456", EmailCodeScene.PASSWORD_RESET))
        .thenReturn(true);
    service.change(5L, new PasswordChangeDto("a@b.com", "123456", "newpassword"), "trace-2");
    ArgumentCaptor<String> hashCaptor = ArgumentCaptor.forClass(String.class);
    Mockito.verify(userService).updatePassword(Mockito.eq(5L), hashCaptor.capture());
    Assertions.assertTrue(BcryptUtil.matches("newpassword", hashCaptor.getValue()));
    Mockito.verify(sessionService, Mockito.times(2)).invalidateUser(5L);
    Mockito.verify(auditLogService)
        .record(
            Mockito.eq(5L),
            Mockito.eq("auth.password-change"),
            Mockito.eq(0),
            Mockito.anyString(),
            Mockito.eq("trace-2"));
    Mockito.verify(mailSender).send(Mockito.any(MailMessage.class));
  }

  /** 修改密码邮箱属于其他用户返回 404，不暴露邮箱占用情况。 */
  @Test
  void changeWithOtherUserEmailReturnsNotFound() {
    Mockito.when(userService.findIdByEmail("other@b.com")).thenReturn(9L);
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class,
            () ->
                service.change(
                    5L, new PasswordChangeDto("other@b.com", "123456", "newpassword"), "trace"));
    Assertions.assertEquals(ErrorCode.NOT_FOUND, exception.getCode());
    Assertions.assertEquals("用户不存在", exception.getMessage());
  }

  /** 修改密码验证码错误返回 400 且密码未更新。 */
  @Test
  void changeWithWrongCodeReturnsInvalidArgument() {
    Mockito.when(userService.findIdByEmail("a@b.com")).thenReturn(5L);
    Mockito.when(emailCodeService.verify("a@b.com", "000000", EmailCodeScene.PASSWORD_RESET))
        .thenReturn(false);
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class,
            () ->
                service.change(
                    5L, new PasswordChangeDto("a@b.com", "000000", "newpassword"), "trace"));
    Assertions.assertEquals(ErrorCode.INVALID_ARGUMENT, exception.getCode());
    Assertions.assertEquals("验证码错误", exception.getMessage());
    Mockito.verify(userService, Mockito.never())
        .updatePassword(Mockito.anyLong(), Mockito.anyString());
  }
}
