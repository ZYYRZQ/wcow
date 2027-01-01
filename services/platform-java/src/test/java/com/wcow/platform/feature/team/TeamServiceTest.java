package com.wcow.platform.feature.team;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.wcow.platform.common.dto.PageDto;
import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.common.serialization.JsonSerializer;
import com.wcow.platform.common.util.RedisUtil;
import com.wcow.platform.feature.project.api.IProjectService;
import com.wcow.platform.feature.team.dto.TeamDto;
import com.wcow.platform.feature.team.dto.TeamUpdateDto;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

/**
 * {@link TeamService} 的单元测试。
 *
 * <p>覆盖创建者与成员权限判定、成员移除后版本推进与缓存重建、删除团队级联清理与分页参数校验。
 */
class TeamServiceTest {

  /** 团队 Mapper mock。 */
  private TeamMapper teamMapper;

  /** 团队成员 Mapper mock。 */
  private TeamMemberMapper teamMemberMapper;

  /** 项目服务 mock。 */
  private IProjectService projectService;

  /** Redis 工具 mock。 */
  private RedisUtil redisUtil;

  /** 被测团队服务。 */
  private TeamService teamService;

  /** 初始化 MyBatis-Plus 实体元数据缓存，供 LambdaQueryWrapper 解析列名。 */
  @BeforeAll
  static void initTableInfo() {
    MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
    TableInfoHelper.initTableInfo(assistant, TeamEntity.class);
    TableInfoHelper.initTableInfo(assistant, TeamMemberEntity.class);
  }

  /** 初始化公共测试依赖。 */
  @BeforeEach
  void setUp() {
    teamMapper = Mockito.mock(TeamMapper.class);
    teamMemberMapper = Mockito.mock(TeamMemberMapper.class);
    projectService = Mockito.mock(IProjectService.class);
    redisUtil = Mockito.mock(RedisUtil.class);
    JsonSerializer jsonSerializer = JsonSerializer.create(JsonSerializer.defaultMapper());
    teamService =
        new TeamService(teamMapper, teamMemberMapper, projectService, redisUtil, jsonSerializer);
  }

  /**
   * 构造测试团队实体。
   *
   * @param id 团队 id
   * @param creatorId 创建者 id
   * @return 团队实体
   */
  private static TeamEntity team(long id, long creatorId) {
    TeamEntity entity = new TeamEntity();
    entity.setId(id);
    entity.setName("team");
    entity.setCreatorId(creatorId);
    entity.setCreated(OffsetDateTime.now());
    entity.setUpdated(OffsetDateTime.now());
    return entity;
  }

  /** T1/T13：成员（非创建者）更新团队名返回 404 团队不存在。 */
  @Test
  void memberCannotUpdateTeamName() {
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class,
            () -> teamService.updateName(2L, 1L, new TeamUpdateDto("new-name")));
    Assertions.assertEquals(ErrorCode.NOT_FOUND, exception.getCode());
    Assertions.assertEquals("团队不存在", exception.getMessage());
    Mockito.verify(teamMapper, Mockito.never()).updateById(Mockito.any(TeamEntity.class));
  }

  /** T2：创建者更新团队名成功。 */
  @Test
  void creatorCanUpdateTeamName() {
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    TeamDto result = teamService.updateName(1L, 1L, new TeamUpdateDto(" new-name "));
    Assertions.assertEquals("new-name", result.name());
    Mockito.verify(teamMapper).updateById(Mockito.any(TeamEntity.class));
  }

  /** T3：移除成员后版本推进，isMember 按新版本重建缓存并返回 false。 */
  @Test
  void removeMemberAdvancesVersionAndRebuildsCache() {
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    Mockito.when(teamMemberMapper.delete(Mockito.any())).thenReturn(1);
    Mockito.when(redisUtil.increment("wcow:team:1")).thenReturn(2L);
    teamService.removeMember(1L, 1L, 2L);
    Mockito.verify(redisUtil).increment("wcow:team:1");

    Mockito.when(redisUtil.get("wcow:team:1")).thenReturn("2");
    Mockito.when(redisUtil.hasKey("wcow:team:members:1:2")).thenReturn(false);
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    Mockito.when(teamMemberMapper.selectList(Mockito.any())).thenReturn(List.of());
    boolean member = teamService.isMember(1L, 2L);
    Assertions.assertFalse(member);
    ArgumentCaptor<String[]> valuesCaptor = ArgumentCaptor.forClass(String[].class);
    Mockito.verify(redisUtil).sAdd(Mockito.eq("wcow:team:members:1:2"), valuesCaptor.capture());
    Assertions.assertArrayEquals(new String[] {"1"}, valuesCaptor.getValue());
    Mockito.verify(redisUtil).expire("wcow:team:members:1:2", Duration.ofSeconds(600));
  }

  /** T1：版本号 key 已存在时 INCR 推进版本号且不额外写入。 */
  @Test
  void invalidateMemberCacheAdvancesExistingVersion() {
    Mockito.when(redisUtil.increment("wcow:team:1")).thenReturn(2L);
    teamService.invalidateMemberCache(1L);
    Mockito.verify(redisUtil).increment("wcow:team:1");
    Mockito.verify(redisUtil, Mockito.never()).set(Mockito.anyString(), Mockito.anyString());
  }

  /** T2：版本号 key 缺失时 INCR 得 1，需写入 2 保证旧缓存失效。 */
  @Test
  void invalidateMemberCacheSetsTwoWhenVersionMissing() {
    Mockito.when(redisUtil.increment("wcow:team:1")).thenReturn(1L);
    teamService.invalidateMemberCache(1L);
    Mockito.verify(redisUtil).increment("wcow:team:1");
    Mockito.verify(redisUtil).set("wcow:team:1", "2");
  }

  /** T6：推进版本号后旧版本成员集合缓存不再命中，isMember 回查数据库返回 true。 */
  @Test
  void invalidateMemberCacheRebuildsMemberSetAndIsMemberReturnsTrue() {
    Mockito.when(redisUtil.increment("wcow:team:1")).thenReturn(2L);
    teamService.invalidateMemberCache(1L);
    Mockito.verify(redisUtil).increment("wcow:team:1");

    TeamMemberEntity membership = new TeamMemberEntity();
    membership.setTeamId(1L);
    membership.setUserId(2L);
    Mockito.when(redisUtil.get("wcow:team:1")).thenReturn("2");
    Mockito.when(redisUtil.hasKey("wcow:team:members:1:2")).thenReturn(false);
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    Mockito.when(teamMemberMapper.selectList(Mockito.any())).thenReturn(List.of(membership));
    Assertions.assertTrue(teamService.isMember(1L, 2L));
    Mockito.verify(redisUtil, Mockito.never()).hasKey("wcow:team:members:1:1");
    Mockito.verify(redisUtil)
        .sAdd(Mockito.eq("wcow:team:members:1:2"), Mockito.any(String[].class));
    Mockito.verify(redisUtil).expire("wcow:team:members:1:2", Duration.ofSeconds(600));
  }

  /** U12：isMember 命中成员集合缓存时直接经 sIsMember 判定。 */
  @Test
  void isMemberReturnsTrueWhenCacheHit() {
    Mockito.when(redisUtil.get("wcow:team:1")).thenReturn("2");
    Mockito.when(redisUtil.hasKey("wcow:team:members:1:2")).thenReturn(true);
    Mockito.when(redisUtil.sIsMember("wcow:team:members:1:2", "2")).thenReturn(true);
    Assertions.assertTrue(teamService.isMember(1L, 2L));
    Mockito.verify(redisUtil).sIsMember("wcow:team:members:1:2", "2");
    Mockito.verify(teamMapper, Mockito.never()).selectById(1L);
  }

  /** T4/T13：成员被移除后访问团队返回 404 团队不存在。 */
  @Test
  void removedMemberGetsNotFoundOnGetTeam() {
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    Mockito.when(redisUtil.get("wcow:team:1")).thenReturn("2");
    Mockito.when(redisUtil.hasKey("wcow:team:members:1:2")).thenReturn(false);
    Mockito.when(teamMemberMapper.selectList(Mockito.any())).thenReturn(List.of());
    PlatformException exception =
        Assertions.assertThrows(PlatformException.class, () -> teamService.get(2L, 1L));
    Assertions.assertEquals(ErrorCode.NOT_FOUND, exception.getCode());
    Assertions.assertEquals("团队不存在", exception.getMessage());
  }

  /** T13：非创建者移除成员返回 404 团队不存在。 */
  @Test
  void nonCreatorCannotRemoveMember() {
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class, () -> teamService.removeMember(2L, 1L, 3L));
    Assertions.assertEquals(ErrorCode.NOT_FOUND, exception.getCode());
    Assertions.assertEquals("团队不存在", exception.getMessage());
    Mockito.verify(teamMemberMapper, Mockito.never()).delete(Mockito.any());
  }

  /** T5：移除创建者返回 404。 */
  @Test
  void removingCreatorReturnsNotFound() {
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class, () -> teamService.removeMember(1L, 1L, 1L));
    Assertions.assertEquals(ErrorCode.NOT_FOUND, exception.getCode());
    Mockito.verify(teamMemberMapper, Mockito.never()).delete(Mockito.any());
  }

  /** T1/T12：删除团队清理项目、成员、团队缓存、邀请码与防重复邀请记录。 */
  @Test
  void deleteTeamCleansDatabaseAndRedis() {
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    Mockito.when(redisUtil.scan("wcow:invite:*")).thenReturn(Set.of("wcow:invite:ABCDEFGH"));
    Mockito.when(redisUtil.get("wcow:invite:ABCDEFGH"))
        .thenReturn("{\"teamId\":\"1\",\"emailHash\":\"abc\"}");

    teamService.delete(1L, 1L);

    Mockito.verify(redisUtil).delete("wcow:team:1");
    Mockito.verify(redisUtil).deleteByPattern("wcow:team:members:1:*");
    Mockito.verify(redisUtil).deleteByPattern("wcow:team:invite:1:*");
    Mockito.verify(redisUtil).delete("wcow:invite:ABCDEFGH");
    Mockito.verify(projectService).deleteByTeamId(1L);
    Mockito.verify(teamMemberMapper).delete(Mockito.any());
    Mockito.verify(teamMapper).deleteById(1L);
  }

  /** T2/T13：删除团队时团队不存在或非创建者均返回 404 团队不存在。 */
  @Test
  void deleteTeamRejectsMissingTeamAndNonCreator() {
    Mockito.when(teamMapper.selectById(9L)).thenReturn(null);
    PlatformException notFound =
        Assertions.assertThrows(PlatformException.class, () -> teamService.delete(1L, 9L));
    Assertions.assertEquals(ErrorCode.NOT_FOUND, notFound.getCode());
    Assertions.assertEquals("团队不存在", notFound.getMessage());

    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    PlatformException nonCreator =
        Assertions.assertThrows(PlatformException.class, () -> teamService.delete(2L, 1L));
    Assertions.assertEquals(ErrorCode.NOT_FOUND, nonCreator.getCode());
    Assertions.assertEquals("团队不存在", nonCreator.getMessage());
    Mockito.verifyNoInteractions(projectService);
  }

  /** 分页查询成员团队返回空页结果且不执行分页查询。 */
  @Test
  void pageMyTeamsReturnsEmptyPage() {
    Mockito.when(teamMemberMapper.selectList(Mockito.any())).thenReturn(List.of());
    Mockito.when(teamMapper.selectList(Mockito.any())).thenReturn(List.of());
    PageDto<TeamDto> result = teamService.pageMyTeams(1L, 1, 10, "name");
    Assertions.assertEquals("0", result.total());
    Assertions.assertTrue(result.list().isEmpty());
    Mockito.verify(teamMapper, Mockito.never()).selectPage(Mockito.any(), Mockito.any());
  }

  /** 成员团队非空时分页查询返回团队分页结果。 */
  @Test
  @SuppressWarnings("unchecked")
  void pageMyTeamsReturnsPagedTeams() {
    TeamMemberEntity membership = new TeamMemberEntity();
    membership.setTeamId(10L);
    membership.setUserId(2L);
    Mockito.when(teamMemberMapper.selectList(Mockito.any())).thenReturn(List.of(membership));
    Mockito.when(teamMapper.selectList(Mockito.any())).thenReturn(List.of(team(10L, 1L)));
    com.baomidou.mybatisplus.extension.plugins.pagination.Page<TeamEntity> page =
        new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 10);
    page.setRecords(List.of(team(10L, 1L)));
    page.setTotal(1L);
    Mockito.when(teamMapper.selectPage(Mockito.any(), Mockito.any())).thenReturn(page);
    PageDto<TeamDto> result = teamService.pageMyTeams(2L, 1, 10, "-name");
    Assertions.assertEquals("1", result.total());
    Assertions.assertEquals(1, result.list().size());
    Assertions.assertEquals("10", result.list().get(0).id());
    Mockito.verify(teamMapper).selectPage(Mockito.any(), Mockito.any());
  }

  /** listTeamIdsByUser 在成员集合为空时仅按创建者查询团队 id。 */
  @Test
  @SuppressWarnings("unchecked")
  void listTeamIdsByUserWithoutMembershipReturnsCreatedTeams() {
    Mockito.when(teamMemberMapper.selectList(Mockito.any())).thenReturn(List.of());
    Mockito.when(teamMapper.selectList(Mockito.any())).thenReturn(List.of(team(1L, 1L)));
    List<Long> teamIds = teamService.listTeamIdsByUser(1L);
    Assertions.assertEquals(List.of(1L), teamIds);
    ArgumentCaptor<LambdaQueryWrapper<TeamEntity>> captor =
        ArgumentCaptor.forClass(LambdaQueryWrapper.class);
    Mockito.verify(teamMapper).selectList(captor.capture());
    Assertions.assertFalse(captor.getValue().getSqlSegment().contains("OR"));
  }

  /** listTeamIdsByUser 在成员集合非空时返回创建团队与成员团队的并集 id。 */
  @Test
  @SuppressWarnings("unchecked")
  void listTeamIdsByUserWithMembershipReturnsUnion() {
    TeamMemberEntity membership = new TeamMemberEntity();
    membership.setTeamId(10L);
    membership.setUserId(1L);
    Mockito.when(teamMemberMapper.selectList(Mockito.any())).thenReturn(List.of(membership));
    Mockito.when(teamMapper.selectList(Mockito.any()))
        .thenReturn(List.of(team(1L, 1L), team(10L, 2L)));
    List<Long> teamIds = teamService.listTeamIdsByUser(1L);
    Assertions.assertEquals(List.of(1L, 10L), teamIds);
    ArgumentCaptor<LambdaQueryWrapper<TeamEntity>> captor =
        ArgumentCaptor.forClass(LambdaQueryWrapper.class);
    Mockito.verify(teamMapper).selectList(captor.capture());
    Assertions.assertTrue(captor.getValue().getSqlSegment().contains("OR"));
  }

  /** L4：PageDto 仅包含 total、list 两个字段。 */
  @Test
  void pageDtoContainsOnlyTotalAndList() {
    PageDto<TeamDto> page = new PageDto<>("0", List.of());
    Assertions.assertEquals(
        List.of("total", "list"),
        Arrays.stream(PageDto.class.getRecordComponents())
            .map(component -> component.getName())
            .toList());
    Assertions.assertEquals("0", page.total());
    Assertions.assertTrue(page.list().isEmpty());
  }

  /** L1：分页与排序参数越界返回 400。 */
  @Test
  void invalidPaginationAndSortReturnInvalidArgument() {
    PlatformException pageZero =
        Assertions.assertThrows(
            PlatformException.class, () -> teamService.pageMyTeams(1L, 0, 10, null));
    Assertions.assertEquals(ErrorCode.INVALID_ARGUMENT, pageZero.getCode());
    PlatformException sizeTooLarge =
        Assertions.assertThrows(
            PlatformException.class, () -> teamService.pageMyTeams(1L, 1, 101, null));
    Assertions.assertEquals(ErrorCode.INVALID_ARGUMENT, sizeTooLarge.getCode());
    PlatformException badSort =
        Assertions.assertThrows(
            PlatformException.class, () -> teamService.pageMyTeams(1L, 1, 10, "foo"));
    Assertions.assertEquals(ErrorCode.INVALID_ARGUMENT, badSort.getCode());
  }
}
