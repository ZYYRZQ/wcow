package com.wcow.platform.feature.auth;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.common.mail.IMailSender;
import com.wcow.platform.common.mail.MailMessage;
import com.wcow.platform.common.serialization.JsonSerializer;
import com.wcow.platform.common.util.BcryptUtil;
import com.wcow.platform.feature.audit.api.IAuditLogService;
import com.wcow.platform.feature.auth.constant.PasswordResetNoticeConstant;
import com.wcow.platform.feature.auth.dto.PasswordChangeDto;
import com.wcow.platform.feature.auth.dto.PasswordResetCreateDto;
import com.wcow.platform.feature.email.api.EmailCodeScene;
import com.wcow.platform.feature.email.api.IEmailCodeService;
import com.wcow.platform.feature.user.api.IUserService;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Service;

/**
 * 密码重置与修改服务。
 *
 * <p>忘记密码与修改密码共用同一流程：校验邮箱与验证码、BCrypt 编码新密码、二次推进会话版本号使旧令牌失效、 写入审计缓冲并发送通知邮件；通知邮件失败返回
 * 502，不回滚密码更新与会话失效。
 */
@Service
public class PasswordResetService {

  /** 用户服务接口。 */
  private final IUserService userService;

  /** 邮箱验证码服务接口。 */
  private final IEmailCodeService emailCodeService;

  /** 会话服务。 */
  private final SessionService sessionService;

  /** 审计日志服务接口。 */
  private final IAuditLogService auditLogService;

  /** 邮件发送端口。 */
  private final IMailSender mailSender;

  /** JSON 序列化门面。 */
  private final JsonSerializer jsonSerializer;

  /**
   * 构造密码重置服务。
   *
   * @param userService 用户服务接口
   * @param emailCodeService 邮箱验证码服务接口
   * @param sessionService 会话服务
   * @param auditLogService 审计日志服务接口
   * @param mailSender 邮件发送端口
   * @param jsonSerializer JSON 序列化门面
   */
  public PasswordResetService(
      IUserService userService,
      IEmailCodeService emailCodeService,
      SessionService sessionService,
      IAuditLogService auditLogService,
      IMailSender mailSender,
      JsonSerializer jsonSerializer) {
    this.userService = userService;
    this.emailCodeService = emailCodeService;
    this.sessionService = sessionService;
    this.auditLogService = auditLogService;
    this.mailSender = mailSender;
    this.jsonSerializer = jsonSerializer;
  }

  /**
   * 忘记密码重置。
   *
   * @param request 重置请求
   * @param traceId 当前请求链路追踪 id
   */
  public void reset(PasswordResetCreateDto request, String traceId) {
    String email = normalize(request.email());
    Long userId = userService.findIdByEmail(email);
    if (userId == null) {
      throw new PlatformException(ErrorCode.NOT_FOUND, "用户不存在");
    }
    if (!emailCodeService.verify(email, request.code(), EmailCodeScene.PASSWORD_RESET)) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "验证码错误");
    }
    String passwordHash = encodePassword(request.password());
    sessionService.invalidateUser(userId).block();
    userService.updatePassword(userId, passwordHash);
    sessionService.invalidateUser(userId).block();
    String detail = jsonSerializer.serializeToString(Map.of("email", email));
    auditLogService.record(userId, "auth.password-reset", 0, detail, traceId);
    sendNoticeMail(email);
  }

  /**
   * 修改当前用户密码。
   *
   * @param operatorId 当前登录用户 id
   * @param request 修改请求
   * @param traceId 当前请求链路追踪 id
   */
  public void change(long operatorId, PasswordChangeDto request, String traceId) {
    String email = normalize(request.email());
    Long userId = userService.findIdByEmail(email);
    if (userId == null || !Objects.equals(userId, operatorId)) {
      throw new PlatformException(ErrorCode.NOT_FOUND, "用户不存在");
    }
    if (!emailCodeService.verify(email, request.code(), EmailCodeScene.PASSWORD_RESET)) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "验证码错误");
    }
    String passwordHash = encodePassword(request.password());
    sessionService.invalidateUser(operatorId).block();
    userService.updatePassword(operatorId, passwordHash);
    sessionService.invalidateUser(operatorId).block();
    String detail = jsonSerializer.serializeToString(Map.of("email", email));
    auditLogService.record(operatorId, "auth.password-change", 0, detail, traceId);
    sendNoticeMail(email);
  }

  /**
   * 编码新密码，超长映射为 400。
   *
   * @param rawPassword 明文密码
   * @return BCrypt 哈希
   */
  private static String encodePassword(String rawPassword) {
    try {
      return BcryptUtil.encode(rawPassword);
    } catch (IllegalArgumentException exception) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "密码长度非法");
    }
  }

  /**
   * 发送密码重置通知邮件，失败抛出 502。
   *
   * @param email 收件邮箱
   */
  private void sendNoticeMail(String email) {
    try {
      mailSender.send(
          new MailMessage(
              List.of(email),
              List.of(),
              List.of(),
              PasswordResetNoticeConstant.SUBJECT,
              PasswordResetNoticeConstant.HTML_TEMPLATE,
              true));
    } catch (PlatformException exception) {
      throw new PlatformException(ErrorCode.UPSTREAM_ERROR, "邮件发送失败");
    } catch (RuntimeException exception) {
      throw new PlatformException(ErrorCode.UPSTREAM_ERROR, "邮件发送失败");
    }
  }

  /**
   * 去空白并转小写。
   *
   * @param value 原始字符串
   * @return 规范化字符串
   */
  private static String normalize(String value) {
    return value == null ? null : value.strip().toLowerCase(Locale.ROOT);
  }
}
