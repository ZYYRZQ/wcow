package com.wcow.platform.feature.user;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.common.mail.IMailSender;
import com.wcow.platform.common.mail.MailMessage;
import com.wcow.platform.common.serialization.JsonSerializer;
import com.wcow.platform.common.util.BcryptUtil;
import com.wcow.platform.feature.audit.api.IAuditLogService;
import com.wcow.platform.feature.email.api.EmailCodeScene;
import com.wcow.platform.feature.email.api.IEmailCodeService;
import com.wcow.platform.feature.user.api.IUserService;
import com.wcow.platform.feature.user.constant.UserCongratulationConstant;
import com.wcow.platform.feature.user.dto.UserCreateDto;
import com.wcow.platform.feature.user.dto.UserDto;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.util.HtmlUtils;

/**
 * 用户业务服务。
 *
 * <p>负责注册、邮箱验证码校验、密码校验与密码更新：注册时邮箱与显示名称统一去空白并转小写， 校验邮箱验证码通过后以 BCrypt 哈希入库；注册成功写审计缓冲并发送祝贺邮件，邮件失败只记日志。
 */
@Service
public class UserService implements IUserService {

  private static final Logger log = LoggerFactory.getLogger(UserService.class);

  /** 用户数据访问接口。 */
  private final UserMapper userMapper;

  /** 邮箱验证码服务接口。 */
  private final IEmailCodeService emailCodeService;

  /** 邮件发送端口。 */
  private final IMailSender mailSender;

  /** 审计日志服务接口。 */
  private final IAuditLogService auditLogService;

  /** JSON 序列化门面。 */
  private final JsonSerializer jsonSerializer;

  /**
   * 构造用户服务。
   *
   * @param userMapper 用户数据访问接口
   * @param emailCodeService 邮箱验证码服务接口
   * @param mailSender 邮件发送端口
   * @param auditLogService 审计日志服务接口
   * @param jsonSerializer JSON 序列化门面
   */
  public UserService(
      UserMapper userMapper,
      IEmailCodeService emailCodeService,
      IMailSender mailSender,
      IAuditLogService auditLogService,
      JsonSerializer jsonSerializer) {
    this.userMapper = userMapper;
    this.emailCodeService = emailCodeService;
    this.mailSender = mailSender;
    this.auditLogService = auditLogService;
    this.jsonSerializer = jsonSerializer;
  }

  /**
   * 注册新用户。
   *
   * @param request 注册请求
   * @param traceId 当前请求链路追踪 id
   * @return 新用户响应载体
   */
  public UserDto create(UserCreateDto request, String traceId) {
    String email = normalize(request.email());
    String username = normalize(request.displayName());
    if (!StringUtils.hasText(email) || !StringUtils.hasText(username)) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "参数非法");
    }
    if (!emailCodeService.verify(email, request.code(), EmailCodeScene.REGISTER)) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "验证码错误");
    }
    String passwordHash;
    try {
      passwordHash = BcryptUtil.encode(request.password());
    } catch (IllegalArgumentException exception) {
      // 密码 UTF-8 字节数超过 72 时 BCrypt 拒绝计算，统一映射为 400
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "密码长度非法");
    }
    OffsetDateTime now = OffsetDateTime.now();
    UserEntity entity = new UserEntity();
    entity.setUsername(username);
    entity.setEmail(email);
    entity.setPasswordHash(passwordHash);
    entity.setCreated(now);
    entity.setUpdated(now);
    try {
      userMapper.insert(entity);
    } catch (DuplicateKeyException exception) {
      // 邮箱或用户名唯一约束冲突（PG 23505）统一映射为 409
      throw new PlatformException(ErrorCode.CONFLICT, "邮箱或用户名已存在");
    }
    String detail = jsonSerializer.serializeToString(Map.of("email", email, "username", username));
    auditLogService.record(entity.getId(), "user.register", 0, detail, traceId);
    sendCongratulationMail(entity.getId(), email, username);
    return new UserDto(
        String.valueOf(entity.getId()),
        entity.getEmail(),
        entity.getUsername(),
        entity.getCreated().toString());
  }

  /**
   * 校验邮箱与密码并返回用户 id。
   *
   * @param email 邮箱
   * @param password 明文密码
   * @return 用户 id
   */
  @Override
  public long authenticate(String email, String password) {
    String normalizedEmail = normalize(email);
    UserEntity user =
        userMapper.selectOne(
            new LambdaQueryWrapper<UserEntity>().eq(UserEntity::getEmail, normalizedEmail));
    if (user == null || !BcryptUtil.matches(password, user.getPasswordHash())) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "邮箱或密码错误");
    }
    return user.getId();
  }

  /**
   * 按邮箱查询用户 id。
   *
   * @param email 邮箱
   * @return 用户 id，不存在返回 null
   */
  @Override
  public Long findIdByEmail(String email) {
    String normalized = normalize(email);
    if (!StringUtils.hasText(normalized)) {
      return null;
    }
    UserEntity user =
        userMapper.selectOne(
            new LambdaQueryWrapper<UserEntity>().eq(UserEntity::getEmail, normalized));
    return user == null ? null : user.getId();
  }

  /**
   * 按用户 id 查询邮箱。
   *
   * @param userId 用户 id
   * @return 邮箱，用户不存在返回 null
   */
  @Override
  public String findEmailById(long userId) {
    UserEntity user = userMapper.selectById(userId);
    return user == null ? null : user.getEmail();
  }

  /**
   * 更新用户密码哈希。
   *
   * @param userId 用户 id
   * @param passwordHash 新密码 BCrypt 哈希
   */
  @Override
  public void updatePassword(long userId, String passwordHash) {
    LambdaUpdateWrapper<UserEntity> wrapper =
        new LambdaUpdateWrapper<UserEntity>()
            .eq(UserEntity::getId, userId)
            .set(UserEntity::getPasswordHash, passwordHash)
            .set(UserEntity::getUpdated, OffsetDateTime.now());
    userMapper.update(null, wrapper);
  }

  /**
   * 发送注册祝贺邮件，失败只记录 ERROR 日志不阻断注册。
   *
   * @param userId 用户 id
   * @param email 邮箱
   * @param username 用户名
   */
  private void sendCongratulationMail(long userId, String email, String username) {
    try {
      String html =
          UserCongratulationConstant.HTML_TEMPLATE.replace(
              UserCongratulationConstant.ACCOUNT_PLACEHOLDER, HtmlUtils.htmlEscape(username));
      mailSender.send(
          new MailMessage(
              List.of(email),
              List.of(),
              List.of(),
              UserCongratulationConstant.SUBJECT,
              html,
              true));
    } catch (PlatformException exception) {
      log.error("注册成功但祝贺邮件发送失败 userId={} email={}", userId, email, exception);
    }
  }

  /**
   * 去空白并统一小写。
   *
   * @param value 原始字符串
   * @return 规范化后的字符串，null 返回 null
   */
  private static String normalize(String value) {
    if (value == null) {
      return null;
    }
    return value.strip().toLowerCase(Locale.ROOT);
  }
}
