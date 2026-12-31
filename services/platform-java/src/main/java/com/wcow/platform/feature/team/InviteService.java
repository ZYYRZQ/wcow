package com.wcow.platform.feature.team;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.feature.team.dto.InvitationCreateDto;
import com.wcow.platform.feature.team.dto.InvitationDto;
import com.wcow.platform.feature.team.dto.TeamMembershipCreateDto;
import com.wcow.platform.feature.team.dto.TeamMembershipDto;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * 团队邀请码服务。
 *
 * <p>邀请码只存 Redis 并设置 TTL，不建数据库表：8 位大写字母数字（字符集去除 I、O、0、1）， 使用 {@code SET NX EX} 写入规避碰撞，冲突重试 3
 * 次；加入成功后删除邀请码。
 */
@Service
public class InviteService {

  /** 邀请码字符集，去除易混淆的 I、O、0、1 后共 32 个字符。 */
  private static final String CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

  /** 邀请码长度。 */
  private static final int CODE_LENGTH = 8;

  /** 默认有效期秒数，24 小时。 */
  private static final int DEFAULT_TTL_SECONDS = 86400;

  /** 最小有效期秒数。 */
  private static final int MIN_TTL_SECONDS = 60;

  /** 最大有效期秒数。 */
  private static final int MAX_TTL_SECONDS = 86400;

  /** 邀请码前缀。 */
  private static final String INVITE_PREFIX = "wcow:invite:";

  /** 安全随机数生成器。 */
  private final SecureRandom random = new SecureRandom();

  /** 团队服务，用于创建者身份判定。 */
  private final TeamService teamService;

  /** 团队数据访问接口。 */
  private final TeamMapper teamMapper;

  /** 团队成员数据访问接口。 */
  private final TeamMemberMapper teamMemberMapper;

  /** Redis 字符串操作模板。 */
  private final StringRedisTemplate redisTemplate;

  /**
   * 构造邀请码服务。
   *
   * @param teamService 团队服务
   * @param teamMapper 团队数据访问接口
   * @param teamMemberMapper 团队成员数据访问接口
   * @param redisTemplate Redis 字符串操作模板
   */
  public InviteService(
      TeamService teamService,
      TeamMapper teamMapper,
      TeamMemberMapper teamMemberMapper,
      StringRedisTemplate redisTemplate) {
    this.teamService = teamService;
    this.teamMapper = teamMapper;
    this.teamMemberMapper = teamMemberMapper;
    this.redisTemplate = redisTemplate;
  }

  /**
   * 创建邀请码，仅团队创建者可调用。
   *
   * @param operatorId 操作者用户 id
   * @param teamId 团队 id
   * @param request 创建邀请码请求
   * @return 邀请码响应载体
   */
  public InvitationDto create(long operatorId, long teamId, InvitationCreateDto request) {
    TeamEntity team = teamMapper.selectById(teamId);
    if (team == null) {
      throw new PlatformException(ErrorCode.NOT_FOUND, "团队不存在");
    }
    if (!teamService.isCreator(teamId, operatorId)) {
      throw new PlatformException(ErrorCode.PERMISSION_DENIED, "仅创建者可管理团队");
    }
    Integer requestedTtl = request == null ? null : request.expiresInSeconds();
    int ttlSeconds = requestedTtl == null ? DEFAULT_TTL_SECONDS : requestedTtl;
    if (ttlSeconds < MIN_TTL_SECONDS || ttlSeconds > MAX_TTL_SECONDS) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "邀请码有效期非法");
    }
    long expiresEpoch = Instant.now().plusSeconds(ttlSeconds).getEpochSecond();
    for (int attempt = 0; attempt < 3; attempt++) {
      String code = generateCode();
      Boolean written =
          redisTemplate
              .opsForValue()
              .setIfAbsent(inviteKey(code), Long.toString(teamId), Duration.ofSeconds(ttlSeconds));
      if (Boolean.TRUE.equals(written)) {
        return new InvitationDto(
            UUID.randomUUID().toString().replace("-", ""),
            String.valueOf(teamId),
            code,
            Instant.ofEpochSecond(expiresEpoch).toString());
      }
    }
    throw new PlatformException(ErrorCode.INTERNAL, "生成邀请码失败");
  }

  /**
   * 使用邀请码加入团队。
   *
   * @param userId 当前用户 id
   * @param request 加入团队请求
   * @return 成员关系响应载体
   */
  public TeamMembershipDto join(long userId, TeamMembershipCreateDto request) {
    String key = inviteKey(request.code());
    String teamIdValue = redisTemplate.opsForValue().get(key);
    if (teamIdValue == null) {
      throw new PlatformException(ErrorCode.NOT_FOUND, "邀请码不存在或已过期");
    }
    long teamId = Long.parseLong(teamIdValue);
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
    redisTemplate.delete(key);
    return new TeamMembershipDto(
        UUID.randomUUID().toString().replace("-", ""),
        String.valueOf(teamId),
        String.valueOf(userId),
        "member");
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
}
