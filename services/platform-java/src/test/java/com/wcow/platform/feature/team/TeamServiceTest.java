package com.wcow.platform.feature.team;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.wcow.platform.common.dto.PageDto;
import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.feature.project.api.IProjectService;
import com.wcow.platform.feature.team.dto.TeamDto;
import com.wcow.platform.feature.team.dto.TeamUpdateDto;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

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

  /** Redis 模板 mock。 */
  private StringRedisTemplate redisTemplate;

  /** Redis 字符串操作 mock。 */
  private ValueOperations<String, String> valueOperations;

  /** Redis 集合操作 mock。 */
  private SetOperations<String, String> setOperations;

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
  @SuppressWarnings("unchecked")
  void setUp() {
    teamMapper = Mockito.mock(TeamMapper.class);
    teamMemberMapper = Mockito.mock(TeamMemberMapper.class);
    projectService = Mockito.mock(IProjectService.class);
    redisTemplate = Mockito.mock(StringRedisTemplate.class);
    valueOperations = Mockito.mock(ValueOperations.class);
    setOperations = Mockito.mock(SetOperations.class);
    Mockito.when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    Mockito.when(redisTemplate.opsForSet()).thenReturn(setOperations);
    teamService = new TeamService(teamMapper, teamMemberMapper, projectService, redisTemplate);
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

  /** T1：成员（非创建者）更新团队名返回 403。 */
  @Test
  void memberCannotUpdateTeamName() {
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class,
            () -> teamService.updateName(2L, 1L, new TeamUpdateDto("new-name")));
    Assertions.assertEquals(ErrorCode.PERMISSION_DENIED, exception.getCode());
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
    Mockito.when(valueOperations.increment("wcow:team:ver:1")).thenReturn(2L);
    teamService.removeMember(1L, 1L, 2L);
    Mockito.verify(valueOperations).increment("wcow:team:ver:1");

    Mockito.when(valueOperations.get("wcow:team:ver:1")).thenReturn("2");
    Mockito.when(redisTemplate.hasKey("wcow:team:members:1:v2")).thenReturn(false);
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    Mockito.when(teamMemberMapper.selectList(Mockito.any())).thenReturn(List.of());
    boolean member = teamService.isMember(1L, 2L);
    Assertions.assertFalse(member);
    ArgumentCaptor<String[]> valuesCaptor = ArgumentCaptor.forClass(String[].class);
    Mockito.verify(setOperations).add(Mockito.eq("wcow:team:members:1:v2"), valuesCaptor.capture());
    Assertions.assertArrayEquals(new String[] {"1"}, valuesCaptor.getValue());
    Mockito.verify(redisTemplate).expire("wcow:team:members:1:v2", Duration.ofSeconds(600));
  }

  /** T4：成员被移除后访问团队返回 403。 */
  @Test
  void removedMemberGetsForbiddenOnGetTeam() {
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    Mockito.when(valueOperations.get("wcow:team:ver:1")).thenReturn("2");
    Mockito.when(redisTemplate.hasKey("wcow:team:members:1:v2")).thenReturn(false);
    Mockito.when(teamMemberMapper.selectList(Mockito.any())).thenReturn(List.of());
    PlatformException exception =
        Assertions.assertThrows(PlatformException.class, () -> teamService.get(2L, 1L));
    Assertions.assertEquals(ErrorCode.PERMISSION_DENIED, exception.getCode());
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

  /** T1：删除团队委托项目服务清理团队项目，并清理成员、团队与 Redis 缓存和邀请码。 */
  @Test
  @SuppressWarnings("unchecked")
  void deleteTeamCleansDatabaseAndRedis() {
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    Cursor<String> memberCursor = Mockito.mock(Cursor.class);
    Mockito.when(memberCursor.hasNext()).thenReturn(false);
    Cursor<String> inviteCursor = Mockito.mock(Cursor.class);
    Mockito.when(inviteCursor.hasNext()).thenReturn(true, false);
    Mockito.when(inviteCursor.next()).thenReturn("wcow:invite:ABCDEFGH");
    Mockito.when(redisTemplate.scan(Mockito.any(ScanOptions.class)))
        .thenReturn(memberCursor, inviteCursor);
    Mockito.when(valueOperations.get("wcow:invite:ABCDEFGH")).thenReturn("1");
    Mockito.when(valueOperations.get("wcow:invite:OTHERKEY")).thenReturn("2");

    teamService.delete(1L, 1L);

    Mockito.verify(redisTemplate).delete("wcow:team:ver:1");
    Mockito.verify(redisTemplate).delete("wcow:invite:ABCDEFGH");
    Mockito.verify(projectService).deleteByTeamId(1L);
    Mockito.verify(teamMemberMapper).delete(Mockito.any());
    Mockito.verify(teamMapper).deleteById(1L);
  }

  /** T2：删除团队时团队不存在返回 404，非创建者返回 403。 */
  @Test
  void deleteTeamRejectsMissingTeamAndNonCreator() {
    Mockito.when(teamMapper.selectById(9L)).thenReturn(null);
    PlatformException notFound =
        Assertions.assertThrows(PlatformException.class, () -> teamService.delete(1L, 9L));
    Assertions.assertEquals(ErrorCode.NOT_FOUND, notFound.getCode());

    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    PlatformException forbidden =
        Assertions.assertThrows(PlatformException.class, () -> teamService.delete(2L, 1L));
    Assertions.assertEquals(ErrorCode.PERMISSION_DENIED, forbidden.getCode());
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
