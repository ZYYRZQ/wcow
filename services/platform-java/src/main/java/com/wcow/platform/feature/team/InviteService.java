package com.wcow.platform.feature.team;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.common.mail.IMailSender;
import com.wcow.platform.common.mail.MailMessage;
import com.wcow.platform.common.serialization.JsonSerializer;
import com.wcow.platform.common.util.DigestUtil;
import com.wcow.platform.common.util.RedisUtil;
import com.wcow.platform.feature.team.constant.TeamInviteMailConstant;
import com.wcow.platform.feature.team.dto.InviteValueDto;
import com.wcow.platform.feature.team.dto.TeamMembershipDto;
import com.wcow.platform.feature.user.api.IUserService;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 团队邀请码服务。
 *
 * <p>邀请改为向被邀请人邮箱投递邀请邮件：8 位邀请码（字符集去除 I、O、0、1）只存 Redis 24 小时， 值绑定团队 id 与邮箱 SHA-256 摘要；同一团队 24
 * 小时内不重复邀请同一邮箱，加入成功推进团队版本号使成员集合缓存立即失效，再删除邀请码与防重复记录。
 */
@Service
public class InviteService {

  /** 邀请码字符集，去除易混淆的 I、O、0、1 后共 32 个字符。 */
  private static final String CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

  /** 邀请码长度。 */
  private static final int CODE_LENGTH = 8;

  /** 邀请码格式校验正则，8 位大写且去除 I、O、0、1。 */
  private static final Pattern CODE_PATTERN = Pattern.compile("^[A-HJ-NP-Z2-9]{8}$");

  /** 邮箱最大长度。 */
  private static final int EMAIL_MAX_LENGTH = 254;

  /** 邮箱格式校验正则。 */
  private static final Pattern EMAIL_PATTERN = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");

  /** 邀请固定有效期 24 小时。 */
  private static final Duration INVITE_TTL = Duration.ofHours(24);

  /** 邀请码前缀。 */
  private static final String INVITE_PREFIX = "wcow:invite:";

  /** 防重复邀请记录前缀。 */
  private static final String DEDUPE_PREFIX = "wcow:team:invite:";

  /** 安全随机数生成器。 */
  private final SecureRandom random = new SecureRandom();

  /** 团队服务，用于创建者与成员身份判定。 */
  private final TeamService teamService;

  /** 团队数据访问接口。 */
  private final TeamMapper teamMapper;

  /** 团队成员数据访问接口。 */
  private final TeamMemberMapper teamMemberMapper;

  /** Redis 访问工具。 */
  private final RedisUtil redisUtil;

  /** 用户服务接口，用于邮箱查询。 */
  private final IUserService userService;

  /** 邮件发送端口。 */
  private final IMailSender mailSender;

  /** JSON 序列化门面。 */
  private final JsonSerializer jsonSerializer;

  /** 前端邀请落地页地址。 */
  private final String inviteUrl;

  /**
   * 构造邀请码服务。
   *
   * @param teamService 团队服务
   * @param teamMapper 团队数据访问接口
   * @param teamMemberMapper 团队成员数据访问接口
   * @param redisUtil Redis 访问工具
   * @param userService 用户服务接口
   * @param mailSender 邮件发送端口
   * @param jsonSerializer JSON 序列化门面
   * @param inviteUrl 前端邀请落地页地址
   */
  public InviteService(
      TeamService teamService,
      TeamMapper teamMapper,
      TeamMemberMapper teamMemberMapper,
      RedisUtil redisUtil,
      IUserService userService,
      IMailSender mailSender,
      JsonSerializer jsonSerializer,
      @Value("${wcow.web.invite-url}") String inviteUrl) {
    this.teamService = teamService;
    this.teamMapper = teamMapper;
    this.teamMemberMapper = teamMemberMapper;
    this.redisUtil = redisUtil;
    this.userService = userService;
    this.mailSender = mailSender;
    this.jsonSerializer = jsonSerializer;
    this.inviteUrl = inviteUrl;
  }

  /**
   * 创建邀请并向被邀请人邮箱发送邀请邮件，仅团队创建者可调用。
   *
   * @param operatorId 操作者用户 id
   * @param teamId 团队 id
   * @param email 被邀请人邮箱
   */
  public void create(long operatorId, long teamId, String email) {
    TeamEntity team = teamMapper.selectById(teamId);
    if (team == null) {
      throw new PlatformException(ErrorCode.NOT_FOUND, "团队不存在");
    }
    if (!teamService.isCreator(teamId, operatorId)) {
      throw new PlatformException(ErrorCode.NOT_FOUND, "团队不存在");
    }
    String normalizedEmail = normalizeEmail(email);
    Long existingUserId = userService.findIdByEmail(normalizedEmail);
    if (existingUserId != null
        && (Objects.equals(existingUserId, team.getCreatorId())
            || teamService.isMember(teamId, existingUserId))) {
      throw new PlatformException(ErrorCode.CONFLICT, "用户已是团队成员");
    }
    String emailHash = DigestUtil.sha256Hex(normalizedEmail);
    String dedupeKey = dedupeKey(teamId, emailHash);
    if (redisUtil.hasKey(dedupeKey)) {
      throw new PlatformException(ErrorCode.CONFLICT, "邀请已发送，24 小时内请勿重复邀请");
    }
    String code = null;
    String value = jsonSerializer.serializeToString(new InviteValueDto(teamId, emailHash));
    for (int attempt = 0; attempt < 3; attempt++) {
      String candidate = generateCode();
      if (redisUtil.setIfAbsent(inviteKey(candidate), value, INVITE_TTL)) {
        code = candidate;
        break;
      }
    }
    if (code == null) {
      throw new PlatformException(ErrorCode.INTERNAL, "生成邀请码失败");
    }
    long expireAt = Instant.now().plus(INVITE_TTL).toEpochMilli();
    redisUtil.set(dedupeKey, Long.toString(expireAt), INVITE_TTL);
    String link = inviteUrl + "?code=" + code;
    try {
      mailSender.send(
          new MailMessage(
              List.of(normalizedEmail),
              List.of(),
              List.of(),
              TeamInviteMailConstant.SUBJECT,
              TeamInviteMailConstant.HTML_TEMPLATE.replace(
                  TeamInviteMailConstant.LINK_PLACEHOLDER, link),
              true));
    } catch (PlatformException exception) {
      // 邮件失败不回滚两条 Redis 记录，24 小时后自然过期，期间防重复仍生效
      throw new PlatformException(ErrorCode.UPSTREAM_ERROR, "邀请邮件发送失败");
    }
  }

  /**
   * 使用邀请码加入团队，写入成员后推进团队版本号使成员集合缓存立即失效，再删除邀请码与防重复记录。
   *
   * @param userId 当前用户 id
   * @param code 邀请码
   * @return 成员关系响应载体
   */
  public TeamMembershipDto join(long userId, String code) {
    String normalizedCode = code == null ? null : code.strip();
    if (normalizedCode == null || !CODE_PATTERN.matcher(normalizedCode).matches()) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "邀请码格式非法");
    }
    String key = inviteKey(normalizedCode);
    String value = redisUtil.get(key);
    if (value == null) {
      throw new PlatformException(ErrorCode.NOT_FOUND, "邀请码不存在或已过期");
    }
    InviteValueDto invite;
    try {
      invite = jsonSerializer.deserialize(value, InviteValueDto.class);
    } catch (RuntimeException exception) {
      throw new PlatformException(ErrorCode.NOT_FOUND, "邀请码不存在或已过期");
    }
    if (invite == null) {
      throw new PlatformException(ErrorCode.NOT_FOUND, "邀请码不存在或已过期");
    }
    long teamId = invite.teamId();
    String emailHash = invite.emailHash();
    String userEmail = normalize(userService.findEmailById(userId));
    if (!StringUtils.hasText(userEmail) || !DigestUtil.sha256Hex(userEmail).equals(emailHash)) {
      throw new PlatformException(ErrorCode.NOT_FOUND, "邀请码不存在或已过期");
    }
    TeamEntity team = teamMapper.selectById(teamId);
    if (team == null) {
      throw new PlatformException(ErrorCode.NOT_FOUND, "团队不存在");
    }
    if (team.getCreatorId() == userId) {
      throw new PlatformException(ErrorCode.CONFLICT, "创建者无需加入团队");
    }
    Long existing =
        teamMemberMapper.selectCount(
            new LambdaQueryWrapper<TeamMemberEntity>()
                .eq(TeamMemberEntity::getTeamId, teamId)
                .eq(TeamMemberEntity::getUserId, userId));
    if (existing != null && existing > 0) {
      throw new PlatformException(ErrorCode.CONFLICT, "已是团队成员");
    }
    TeamMemberEntity entity = new TeamMemberEntity();
    entity.setTeamId(teamId);
    entity.setUserId(userId);
    entity.setCreated(OffsetDateTime.now());
    try {
      teamMemberMapper.insert(entity);
    } catch (DuplicateKeyException exception) {
      // 并发重复加入触发联合主键冲突统一映射为 409
      throw new PlatformException(ErrorCode.CONFLICT, "已是团队成员");
    }
    teamService.invalidateMemberCache(teamId);
    redisUtil.delete(key);
    redisUtil.delete(dedupeKey(teamId, emailHash));
    return new TeamMembershipDto(String.valueOf(teamId), String.valueOf(userId));
  }

  /**
   * 生成指定位数的随机邀请码。
   *
   * @return 邀请码
   */
  private String generateCode() {
    StringBuilder builder = new StringBuilder(CODE_LENGTH);
    for (int index = 0; index < CODE_LENGTH; index++) {
      builder.append(CODE_ALPHABET.charAt(random.nextInt(CODE_ALPHABET.length())));
    }
    return builder.toString();
  }

  /**
   * 构造邀请码 Redis key。
   *
   * @param code 邀请码
   * @return Redis key
   */
  private static String inviteKey(String code) {
    return INVITE_PREFIX + code;
  }

  /**
   * 构造防重复邀请记录 Redis key。
   *
   * @param teamId 团队 id
   * @param emailHash 邮箱摘要
   * @return Redis key
   */
  static String dedupeKey(long teamId, String emailHash) {
    return DEDUPE_PREFIX + teamId + ":" + emailHash;
  }

  /**
   * 校验并规范化邮箱，去空白并转小写。
   *
   * @param email 原始邮箱
   * @return 规范化邮箱
   */
  private static String normalizeEmail(String email) {
    if (!StringUtils.hasText(email)) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "邮箱格式非法");
    }
    String normalized = email.strip().toLowerCase(Locale.ROOT);
    if (normalized.length() > EMAIL_MAX_LENGTH || !EMAIL_PATTERN.matcher(normalized).matches()) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "邮箱格式非法");
    }
    return normalized;
  }

  /**
   * 去空白并统一小写。
   *
   * @param value 原始字符串
   * @return 规范化字符串，null 返回 null
   */
  private static String normalize(String value) {
    return value == null ? null : value.strip().toLowerCase(Locale.ROOT);
  }
}
