package com.wcow.platform.feature.team;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wcow.platform.common.dto.PageDto;
import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.common.serialization.JsonSerializer;
import com.wcow.platform.common.util.RedisUtil;
import com.wcow.platform.feature.project.api.IProjectService;
import com.wcow.platform.feature.team.api.ITeamService;
import com.wcow.platform.feature.team.dto.InviteValueDto;
import com.wcow.platform.feature.team.dto.TeamDto;
import com.wcow.platform.feature.team.dto.TeamUpdateDto;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

/**
 * 团队与成员业务服务。
 *
 * <p>负责团队 CRUD、双角色判定（isCreator / isMember）与成员移除。成员关系使用 Redis 版本号缓存： 版本号 key 为 {@code
 * wcow:team:{teamId}}（缺省按 1），成员集合 key 为 {@code wcow:team:members:{teamId}:{version}}（TTL 10
 * 分钟）；成员加入成功后与成员移除后均 INCR 版本号使旧缓存自然失效。
 */
@Service
public class TeamService implements ITeamService {

  /** 团队名称最大长度。 */
  private static final int NAME_MAX_LENGTH = 32;

  /** 团队数据访问接口。 */
  private final TeamMapper teamMapper;

  /** 团队成员数据访问接口。 */
  private final TeamMemberMapper teamMemberMapper;

  /** 项目服务接口，用于团队删除时委托清理项目。 */
  private final IProjectService projectService;

  /** Redis 访问工具。 */
  private final RedisUtil redisUtil;

  /** JSON 序列化门面。 */
  private final JsonSerializer jsonSerializer;

  /**
   * 构造团队服务。
   *
   * @param teamMapper 团队数据访问接口
   * @param teamMemberMapper 团队成员数据访问接口
   * @param projectService 项目服务接口
   * @param redisUtil Redis 访问工具
   * @param jsonSerializer JSON 序列化门面
   */
  public TeamService(
      TeamMapper teamMapper,
      TeamMemberMapper teamMemberMapper,
      IProjectService projectService,
      RedisUtil redisUtil,
      JsonSerializer jsonSerializer) {
    this.teamMapper = teamMapper;
    this.teamMemberMapper = teamMemberMapper;
    this.projectService = projectService;
    this.redisUtil = redisUtil;
    this.jsonSerializer = jsonSerializer;
  }

  /**
   * 创建团队，创建者身份固定为当前用户且不可变更。
   *
   * @param userId 当前用户 id
   * @param name 团队名称
   * @return 新团队响应载体
   */
  public TeamDto create(long userId, String name) {
    if (!StringUtils.hasText(name)) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "团队名称不能为空");
    }
    String normalized = name.strip();
    if (normalized.length() > NAME_MAX_LENGTH) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "团队名称不能超过 32 个字符");
    }
    OffsetDateTime now = OffsetDateTime.now();
    TeamEntity entity = new TeamEntity();
    entity.setName(normalized);
    entity.setCreatorId(userId);
    entity.setCreated(now);
    entity.setUpdated(now);
    teamMapper.insert(entity);
    return toDto(entity);
  }

  /**
   * 分页查询当前用户作为创建者或成员的团队。
   *
   * @param userId 当前用户 id
   * @param page 页码，最小 1
   * @param size 每页条数，1 到 100
   * @param sort 排序参数，仅允许 name / -name
   * @return 团队分页结果
   */
  public PageDto<TeamDto> pageMyTeams(long userId, int page, int size, String sort) {
    validatePage(page, size);
    boolean descending = resolveDescending(sort);
    List<Long> teamIds = listTeamIdsByUser(userId);
    if (CollectionUtils.isEmpty(teamIds)) {
      return new PageDto<>("0", List.of());
    }
    LambdaQueryWrapper<TeamEntity> wrapper =
        new LambdaQueryWrapper<TeamEntity>()
            .in(TeamEntity::getId, teamIds)
            .orderBy(true, !descending, TeamEntity::getName);
    Page<TeamEntity> result = teamMapper.selectPage(new Page<>(page, size), wrapper);
    List<TeamDto> list = result.getRecords().stream().map(this::toDto).toList();
    return new PageDto<>(String.valueOf(result.getTotal()), list);
  }

  /**
   * 查询用户作为创建者或成员所属的全部团队 id。
   *
   * @param userId 用户 id
   * @return 团队 id 列表
   */
  @Override
  public List<Long> listTeamIdsByUser(long userId) {
    List<Long> memberTeamIds =
        teamMemberMapper
            .selectList(
                new LambdaQueryWrapper<TeamMemberEntity>().eq(TeamMemberEntity::getUserId, userId))
            .stream()
            .map(TeamMemberEntity::getTeamId)
            .toList();
    LambdaQueryWrapper<TeamEntity> wrapper =
        new LambdaQueryWrapper<TeamEntity>().eq(TeamEntity::getCreatorId, userId);
    if (!CollectionUtils.isEmpty(memberTeamIds)) {
      wrapper.or().in(TeamEntity::getId, memberTeamIds);
    }
    return teamMapper.selectList(wrapper).stream().map(TeamEntity::getId).toList();
  }

  /**
   * 查询团队详情，非成员返回 404 团队不存在。
   *
   * @param userId 当前用户 id
   * @param teamId 团队 id
   * @return 团队响应载体
   */
  public TeamDto get(long userId, long teamId) {
    TeamEntity entity = requireTeam(teamId);
    if (!isMember(teamId, userId)) {
      throw new PlatformException(ErrorCode.NOT_FOUND, "团队不存在");
    }
    return toDto(entity);
  }

  /**
   * 更新团队名称，仅创建者可调用。
   *
   * @param userId 当前用户 id
   * @param teamId 团队 id
   * @param request 更新请求
   * @return 更新后的团队响应载体
   */
  public TeamDto updateName(long userId, long teamId, TeamUpdateDto request) {
    TeamEntity entity = requireTeam(teamId);
    if (!isCreator(teamId, userId)) {
      throw new PlatformException(ErrorCode.NOT_FOUND, "团队不存在");
    }
    if (!StringUtils.hasText(request.name())) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "团队名称不能为空");
    }
    entity.setName(request.name().strip());
    entity.setUpdated(OffsetDateTime.now());
    teamMapper.updateById(entity);
    return toDto(entity);
  }

  /**
   * 删除团队及其成员、项目、密钥、任务，并清理 Redis 团队缓存与邀请码。
   *
   * @param userId 当前用户 id
   * @param teamId 团队 id
   */
  @Transactional
  public void delete(long userId, long teamId) {
    TeamEntity entity = requireTeam(teamId);
    if (!isCreator(teamId, userId)) {
      throw new PlatformException(ErrorCode.NOT_FOUND, "团队不存在");
    }
    cleanupTeamRedis(teamId);
    projectService.deleteByTeamId(teamId);
    teamMemberMapper.delete(
        new LambdaQueryWrapper<TeamMemberEntity>().eq(TeamMemberEntity::getTeamId, teamId));
    teamMapper.deleteById(teamId);
  }

  /**
   * 判断用户是否为团队创建者。
   *
   * @param teamId 团队 id
   * @param userId 用户 id
   * @return true 表示是创建者
   */
  public boolean isCreator(long teamId, long userId) {
    TeamEntity entity = teamMapper.selectById(teamId);
    return entity != null && Objects.equals(entity.getCreatorId(), userId);
  }

  /**
   * 判断用户是否为团队成员（含创建者）。
   *
   * <p>优先读取 Redis 版本号缓存；缓存不存在时回查数据库创建者与全部成员，回填集合缓存并设置 10 分钟 TTL。
   *
   * @param teamId 团队 id
   * @param userId 用户 id
   * @return true 表示是成员
   */
  @Override
  public boolean isMember(long teamId, long userId) {
    String versionValue = redisUtil.get(versionKey(teamId));
    long version = 1L;
    if (StringUtils.hasText(versionValue)) {
      version = Long.parseLong(versionValue);
    }
    String key = membersKey(teamId, version);
    if (redisUtil.hasKey(key)) {
      return redisUtil.sIsMember(key, Long.toString(userId));
    }
    TeamEntity entity = teamMapper.selectById(teamId);
    if (entity == null) {
      return false;
    }
    Set<String> members = new HashSet<>();
    members.add(String.valueOf(entity.getCreatorId()));
    List<TeamMemberEntity> rows =
        teamMemberMapper.selectList(
            new LambdaQueryWrapper<TeamMemberEntity>().eq(TeamMemberEntity::getTeamId, teamId));
    for (TeamMemberEntity row : rows) {
      members.add(String.valueOf(row.getUserId()));
    }
    redisUtil.sAdd(key, members.toArray(String[]::new));
    redisUtil.expire(key, Duration.ofSeconds(600));
    return members.contains(String.valueOf(userId));
  }

  /**
   * 移除团队成员，成功后推进团队版本号使旧成员缓存立即失效。
   *
   * @param operatorId 操作者用户 id
   * @param teamId 团队 id
   * @param memberUserId 被移除成员用户 id
   */
  public void removeMember(long operatorId, long teamId, long memberUserId) {
    TeamEntity entity = requireTeam(teamId);
    if (!isCreator(teamId, operatorId)) {
      throw new PlatformException(ErrorCode.NOT_FOUND, "团队不存在");
    }
    if (Objects.equals(entity.getCreatorId(), memberUserId)) {
      throw new PlatformException(ErrorCode.NOT_FOUND, "成员不存在");
    }
    int deleted =
        teamMemberMapper.delete(
            new LambdaQueryWrapper<TeamMemberEntity>()
                .eq(TeamMemberEntity::getTeamId, teamId)
                .eq(TeamMemberEntity::getUserId, memberUserId));
    if (deleted == 0) {
      throw new PlatformException(ErrorCode.NOT_FOUND, "成员不存在");
    }
    invalidateMemberCache(teamId);
  }

  /**
   * 推进团队版本号使成员集合缓存立即失效，成员加入成功与成员移除共用。
   *
   * <p>版本号 key 缺失时 INCR 得到 1 与缺省版本相同，需置为 2 才能保证旧缓存失效。
   *
   * @param teamId 团队 id
   */
  public void invalidateMemberCache(long teamId) {
    String key = versionKey(teamId);
    long next = redisUtil.increment(key);
    // 版本号缺失时 INCR 得到 1 与缺省版本相同，需推进到 2 才能保证旧缓存失效
    if (next <= 1) {
      redisUtil.set(key, "2");
    }
  }

  /**
   * 清理团队相关 Redis key：版本号、全部版本成员集合与指向该团队的邀请码。
   *
   * @param teamId 团队 id
   */
  private void cleanupTeamRedis(long teamId) {
    redisUtil.delete(versionKey(teamId));
    redisUtil.deleteByPattern("wcow:team:members:" + teamId + ":*");
    redisUtil.deleteByPattern("wcow:team:invite:" + teamId + ":*");
    for (String key : redisUtil.scan("wcow:invite:*")) {
      String value = redisUtil.get(key);
      if (!StringUtils.hasText(value)) {
        continue;
      }
      try {
        InviteValueDto invite = jsonSerializer.deserialize(value, InviteValueDto.class);
        if (invite != null && invite.teamId() == teamId) {
          redisUtil.delete(key);
        }
      } catch (RuntimeException exception) {
        // 非法邀请值直接忽略，不影响团队删除
      }
    }
  }

  /**
   * 查询团队并校验存在性。
   *
   * @param teamId 团队 id
   * @return 团队实体
   */
  private TeamEntity requireTeam(long teamId) {
    TeamEntity entity = teamMapper.selectById(teamId);
    if (entity == null) {
      throw new PlatformException(ErrorCode.NOT_FOUND, "团队不存在");
    }
    return entity;
  }

  /**
   * 将实体转换为响应载体。
   *
   * @param entity 团队实体
   * @return 团队响应载体
   */
  private TeamDto toDto(TeamEntity entity) {
    return new TeamDto(
        String.valueOf(entity.getId()), entity.getName(), entity.getCreated().toString());
  }

  /**
   * 构造团队版本号 key。
   *
   * @param teamId 团队 id
   * @return Redis key
   */
  private static String versionKey(long teamId) {
    return "wcow:team:" + teamId;
  }

  /**
   * 构造团队指定版本的成员集合 key。
   *
   * @param teamId 团队 id
   * @param version 成员关系版本号
   * @return Redis key
   */
  private static String membersKey(long teamId, long version) {
    return "wcow:team:members:" + teamId + ":" + version;
  }

  /**
   * 校验分页参数边界。
   *
   * @param page 页码
   * @param size 每页条数
   */
  private static void validatePage(int page, int size) {
    if (page < 1 || size < 1 || size > 100) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "分页参数非法");
    }
  }

  /**
   * 解析排序参数。
   *
   * @param sort 排序参数
   * @return true 表示降序
   */
  private static boolean resolveDescending(String sort) {
    if (sort == null) {
      return false;
    }
    if ("name".equals(sort)) {
      return false;
    }
    if ("-name".equals(sort)) {
      return true;
    }
    throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "排序参数非法");
  }
}
