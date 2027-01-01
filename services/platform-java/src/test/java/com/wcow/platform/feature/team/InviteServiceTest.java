package com.wcow.platform.feature.team;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.feature.team.dto.InvitationCreateDto;
import com.wcow.platform.feature.team.dto.InvitationDto;
import com.wcow.platform.feature.team.dto.TeamMembershipCreateDto;
import com.wcow.platform.feature.team.dto.TeamMembershipDto;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/**
 * {@link InviteService} 的单元测试。
 *
 * <p>覆盖邀请码字符集、不存在邀请码、创建者重复加入、已是成员重复加入与加入成功后删除邀请码。
 */
class InviteServiceTest {

  /** 团队服务 mock。 */
  private TeamService teamService;

  /** 团队 Mapper mock。 */
  private TeamMapper teamMapper;

  /** 团队成员 Mapper mock。 */
  private TeamMemberMapper teamMemberMapper;

  /** Redis 模板 mock。 */
  private StringRedisTemplate redisTemplate;

  /** Redis 字符串操作 mock。 */
  private ValueOperations<String, String> valueOperations;

  /** 被测邀请服务。 */
  private InviteService inviteService;

  /** 初始化公共测试依赖。 */
  @BeforeEach
  @SuppressWarnings("unchecked")
  void setUp() {
    teamService = Mockito.mock(TeamService.class);
    teamMapper = Mockito.mock(TeamMapper.class);
    teamMemberMapper = Mockito.mock(TeamMemberMapper.class);
    redisTemplate = Mockito.mock(StringRedisTemplate.class);
    valueOperations = Mockito.mock(ValueOperations.class);
    Mockito.when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    inviteService = new InviteService(teamService, teamMapper, teamMemberMapper, redisTemplate);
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

  /** I1：邀请码为 8 位且不含 I、O、0、1。 */
  @Test
  void generatedCodeUsesRequiredAlphabet() {
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    Mockito.when(teamService.isCreator(1L, 1L)).thenReturn(true);
    Mockito.when(
            valueOperations.setIfAbsent(
                Mockito.anyString(), Mockito.eq("1"), Mockito.eq(Duration.ofSeconds(86400))))
        .thenReturn(true);
    InvitationDto invitation = inviteService.create(1L, 1L, new InvitationCreateDto(null));
    Assertions.assertEquals(8, invitation.code().length());
    Assertions.assertTrue(invitation.code().matches("^[A-HJ-NP-Z2-9]{8}$"));
    Assertions.assertNotNull(invitation.expiresAt());
    Assertions.assertEquals(
        List.of("code", "expiresAt"),
        Arrays.stream(InvitationDto.class.getRecordComponents()).map(c -> c.getName()).toList());
    ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
    Mockito.verify(valueOperations)
        .setIfAbsent(keyCaptor.capture(), Mockito.eq("1"), Mockito.eq(Duration.ofSeconds(86400)));
    Assertions.assertEquals("wcow:invite:" + invitation.code(), keyCaptor.getValue());
  }

  /** I2：使用不存在的邀请码返回 404。 */
  @Test
  void joinWithUnknownCodeReturnsNotFound() {
    Mockito.when(valueOperations.get("wcow:invite:ABCDEFGH")).thenReturn(null);
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class,
            () -> inviteService.join(2L, new TeamMembershipCreateDto("ABCDEFGH")));
    Assertions.assertEquals(ErrorCode.NOT_FOUND, exception.getCode());
  }

  /** I3：创建者加入自己团队返回 409。 */
  @Test
  void creatorCannotJoinOwnTeam() {
    Mockito.when(valueOperations.get("wcow:invite:ABCDEFGH")).thenReturn("1");
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class,
            () -> inviteService.join(1L, new TeamMembershipCreateDto("ABCDEFGH")));
    Assertions.assertEquals(ErrorCode.CONFLICT, exception.getCode());
  }

  /** I4：已是成员重复加入返回 409。 */
  @Test
  void existingMemberCannotJoinAgain() {
    Mockito.when(valueOperations.get("wcow:invite:ABCDEFGH")).thenReturn("1");
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    Mockito.when(teamMemberMapper.selectCount(Mockito.any())).thenReturn(1L);
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class,
            () -> inviteService.join(2L, new TeamMembershipCreateDto("ABCDEFGH")));
    Assertions.assertEquals(ErrorCode.CONFLICT, exception.getCode());
  }

  /** I5：加入成功后邀请码被删除且返回成员关系。 */
  @Test
  void joinSuccessDeletesInviteCode() {
    Mockito.when(valueOperations.get("wcow:invite:ABCDEFGH")).thenReturn("1");
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    Mockito.when(teamMemberMapper.selectCount(Mockito.any())).thenReturn(0L);
    Mockito.when(teamMemberMapper.insert(Mockito.any(TeamMemberEntity.class))).thenReturn(1);
    TeamMembershipDto membership = inviteService.join(2L, new TeamMembershipCreateDto("ABCDEFGH"));
    Assertions.assertEquals("1", membership.teamId());
    Assertions.assertEquals("2", membership.userId());
    Assertions.assertEquals(
        List.of("teamId", "userId"),
        Arrays.stream(TeamMembershipDto.class.getRecordComponents())
            .map(c -> c.getName())
            .toList());
    Mockito.verify(redisTemplate).delete("wcow:invite:ABCDEFGH");
    Mockito.verify(teamMemberMapper).insert(Mockito.any(TeamMemberEntity.class));
  }
}
