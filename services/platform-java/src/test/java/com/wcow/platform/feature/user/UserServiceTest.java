package com.wcow.platform.feature.user;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.common.mail.IMailSender;
import com.wcow.platform.common.mail.MailMessage;
import com.wcow.platform.common.serialization.JsonSerializer;
import com.wcow.platform.common.util.BcryptUtil;
import com.wcow.platform.feature.audit.api.IAuditLogService;
import com.wcow.platform.feature.email.api.EmailCodeScene;
import com.wcow.platform.feature.email.api.IEmailCodeService;
import com.wcow.platform.feature.user.dto.UserCreateDto;
import com.wcow.platform.feature.user.dto.UserDto;
import java.time.OffsetDateTime;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.dao.DuplicateKeyException;

/**
 * {@link UserService} 的单元测试。
 *
 * <p>覆盖注册验证码校验、唯一约束冲突映射 409、注册字段规范化、审计记录、祝贺邮件失败不阻断注册与登录密码校验。
 */
class UserServiceTest {

  /** 用户 Mapper mock。 */
  private UserMapper mapper;

  /** 邮箱验证码服务 mock。 */
  private IEmailCodeService emailCodeService;

  /** 邮件发送端口 mock。 */
  private IMailSender mailSender;

  /** 审计日志服务 mock。 */
  private IAuditLogService auditLogService;

  /** 被测用户服务。 */
  private UserService service;

  /** 初始化 MyBatis-Plus 实体元数据缓存，供 Lambda 条件构造器解析列名。 */
  @BeforeAll
  static void initTableInfo() {
    MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
    TableInfoHelper.initTableInfo(assistant, UserEntity.class);
  }

  /** 初始化公共测试依赖。 */
  @BeforeEach
  void setUp() {
    mapper = Mockito.mock(UserMapper.class);
    emailCodeService = Mockito.mock(IEmailCodeService.class);
    mailSender = Mockito.mock(IMailSender.class);
    auditLogService = Mockito.mock(IAuditLogService.class);
    JsonSerializer jsonSerializer = JsonSerializer.create(JsonSerializer.defaultMapper());
    service =
        new UserService(mapper, emailCodeService, mailSender, auditLogService, jsonSerializer);
    Mockito.when(emailCodeService.verify(Mockito.anyString(), Mockito.anyString(), Mockito.any()))
        .thenReturn(true);
  }

  /** T1：正确验证码注册成功，写审计缓冲并发送祝贺邮件。 */
  @Test
  void createWithValidCodeRecordsAuditAndSendsMail() {
    Mockito.when(mapper.insert(Mockito.any(UserEntity.class)))
        .thenAnswer(
            invocation -> {
              UserEntity entity = invocation.getArgument(0);
              entity.setId(12L);
              return 1;
            });
    UserDto user =
        service.create(new UserCreateDto(" A@B.COM ", "password1", " Alice ", "123456"), "trace-1");
    Assertions.assertEquals("12", user.id());
    Assertions.assertEquals("a@b.com", user.email());
    Assertions.assertEquals("alice", user.displayName());
    Assertions.assertNotNull(user.createdAt());
    Mockito.verify(emailCodeService).verify("a@b.com", "123456", EmailCodeScene.REGISTER);
    ArgumentCaptor<String> detailCaptor = ArgumentCaptor.forClass(String.class);
    Mockito.verify(auditLogService)
        .record(
            Mockito.eq(12L),
            Mockito.eq("user.register"),
            Mockito.eq(0),
            detailCaptor.capture(),
            Mockito.eq("trace-1"));
    Assertions.assertTrue(detailCaptor.getValue().contains("a@b.com"));
    ArgumentCaptor<MailMessage> mailCaptor = ArgumentCaptor.forClass(MailMessage.class);
    Mockito.verify(mailSender).send(mailCaptor.capture());
    Assertions.assertEquals("a@b.com", mailCaptor.getValue().to().get(0));
    Assertions.assertEquals("欢迎加入 wcow", mailCaptor.getValue().subject());
  }

  /** T2：验证码错误返回 400 且不插入用户。 */
  @Test
  void createWithWrongCodeReturnsInvalidArgument() {
    Mockito.when(emailCodeService.verify(Mockito.anyString(), Mockito.anyString(), Mockito.any()))
        .thenReturn(false);
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class,
            () ->
                service.create(
                    new UserCreateDto("a@b.com", "password1", "alice", "000000"), "trace"));
    Assertions.assertEquals(ErrorCode.INVALID_ARGUMENT, exception.getCode());
    Assertions.assertEquals("验证码错误", exception.getMessage());
    Mockito.verify(mapper, Mockito.never()).insert(Mockito.any(UserEntity.class));
  }

  /** T3：同一验证码第二次注册返回 400 验证码错误。 */
  @Test
  void createWithConsumedCodeReturnsInvalidArgument() {
    Mockito.when(emailCodeService.verify(Mockito.anyString(), Mockito.anyString(), Mockito.any()))
        .thenReturn(true, false);
    Mockito.when(mapper.insert(Mockito.any(UserEntity.class)))
        .thenAnswer(
            invocation -> {
              UserEntity entity = invocation.getArgument(0);
              entity.setId(1L);
              return 1;
            });
    service.create(new UserCreateDto("a@b.com", "password1", "alice", "123456"), "trace");
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class,
            () ->
                service.create(
                    new UserCreateDto("a@b.com", "password1", "alice", "123456"), "trace"));
    Assertions.assertEquals(ErrorCode.INVALID_ARGUMENT, exception.getCode());
    Assertions.assertEquals("验证码错误", exception.getMessage());
  }

  /** T4：邮箱已存在且验证码正确返回 409 CONFLICT，验证码已消费。 */
  @Test
  void duplicateEmailOrUsernameReturnsConflict() {
    Mockito.when(mapper.insert(Mockito.any(UserEntity.class)))
        .thenThrow(new DuplicateKeyException("duplicate"));
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class,
            () ->
                service.create(
                    new UserCreateDto("A@B.com", "password1", "Alice", "123456"), "trace"));
    Assertions.assertEquals(ErrorCode.CONFLICT, exception.getCode());
    Assertions.assertEquals("邮箱或用户名已存在", exception.getMessage());
    Mockito.verify(emailCodeService).verify("a@b.com", "123456", EmailCodeScene.REGISTER);
  }

  /** T5：祝贺邮件抛 UPSTREAM_ERROR 时注册仍成功。 */
  @Test
  void createSucceedsWhenCongratulationMailFails() {
    Mockito.when(mapper.insert(Mockito.any(UserEntity.class)))
        .thenAnswer(
            invocation -> {
              UserEntity entity = invocation.getArgument(0);
              entity.setId(8L);
              return 1;
            });
    Mockito.doThrow(new PlatformException(ErrorCode.UPSTREAM_ERROR, "邮件发送失败"))
        .when(mailSender)
        .send(Mockito.any(MailMessage.class));
    UserDto user =
        service.create(new UserCreateDto("a@b.com", "password1", "alice", "123456"), "trace");
    Assertions.assertEquals("8", user.id());
    Mockito.verify(auditLogService)
        .record(
            Mockito.eq(8L),
            Mockito.eq("user.register"),
            Mockito.eq(0),
            Mockito.anyString(),
            Mockito.eq("trace"));
  }

  /** 登录密码错误返回 400 INVALID_ARGUMENT，密码正确返回用户 id。 */
  @Test
  void authenticateChecksPassword() {
    UserEntity entity = new UserEntity();
    entity.setId(5L);
    entity.setEmail("a@b.com");
    entity.setUsername("alice");
    entity.setPasswordHash(BcryptUtil.encode("password1"));
    entity.setCreated(OffsetDateTime.now());
    entity.setUpdated(OffsetDateTime.now());
    Mockito.when(mapper.selectOne(Mockito.any())).thenReturn(entity);
    Assertions.assertEquals(5L, service.authenticate(" A@B.COM ", "password1"));
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class, () -> service.authenticate("a@b.com", "wrongpass"));
    Assertions.assertEquals(ErrorCode.INVALID_ARGUMENT, exception.getCode());
    Assertions.assertEquals("邮箱或密码错误", exception.getMessage());
  }

  /** findIdByEmail 与 findEmailById 返回对应查询结果，updatePassword 更新密码列。 */
  @Test
  void findAndUpdateMethodsDelegateToMapper() {
    UserEntity entity = new UserEntity();
    entity.setId(5L);
    entity.setEmail("a@b.com");
    Mockito.when(mapper.selectOne(Mockito.any())).thenReturn(entity);
    Mockito.when(mapper.selectById(5L)).thenReturn(entity);
    Assertions.assertEquals(5L, service.findIdByEmail(" A@B.COM "));
    Assertions.assertEquals("a@b.com", service.findEmailById(5L));
    service.updatePassword(5L, "hash");
    Mockito.verify(mapper).update(Mockito.isNull(), Mockito.any());
  }
}
