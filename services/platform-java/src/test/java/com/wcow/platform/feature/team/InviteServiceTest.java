package com.wcow.platform.feature.team;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.common.mail.IMailSender;
import com.wcow.platform.common.mail.MailMessage;
import com.wcow.platform.common.serialization.JsonSerializer;
import com.wcow.platform.common.util.DigestUtil;
import com.wcow.platform.common.util.RedisUtil;
import com.wcow.platform.feature.team.dto.InviteValueDto;
import com.wcow.platform.feature.team.dto.TeamMembershipDto;
import com.wcow.platform.feature.user.api.IUserService;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

/**
 * {@link InviteService} 的单元测试。
 *
 * <p>覆盖邀请邮件投递、邀请码与防重复记录写入、重复邀请与成员冲突、邮件失败保留记录、邀请码校验与邮箱摘要匹配、加入成功删除两条记录。
 */
class InviteServiceTest {

  /** 团队服务 mock。 */
  private TeamService teamService;

  /** 团队 Mapper mock。 */
  private TeamMapper teamMapper;

  /** 团队成员 Mapper mock。 */
  private TeamMemberMapper teamMemberMapper;

  /** Redis 工具 mock。 */
  private RedisUtil redisUtil;

  /** 用户服务 mock。 */
  private IUserService userService;

  /** 邮件发送端口 mock。 */
  private IMailSender mailSender;

  /** JSON 序列化门面。 */
  private JsonSerializer jsonSerializer;

  /** 被测邀请服务。 */
  private InviteService inviteService;

  /** 初始化公共测试依赖。 */
  @BeforeEach
  void setUp() {
    teamService = Mockito.mock(TeamService.class);
    teamMapper = Mockito.mock(TeamMapper.class);
    teamMemberMapper = Mockito.mock(TeamMemberMapper.class);
    redisUtil = Mockito.mock(RedisUtil.class);
    userService = Mockito.mock(IUserService.class);
    mailSender = Mockito.mock(IMailSender.class);
    jsonSerializer = JsonSerializer.create(JsonSerializer.defaultMapper());
    inviteService =
        new InviteService(
            teamService,
            teamMapper,
            teamMemberMapper,
            redisUtil,
            userService,
            mailSender,
            jsonSerializer,
            "http://localhost:3000/invite");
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

  /**
   * 构造邀请码 Redis 值。
   *
   * @param teamId 团队 id
   * @param email 被邀请人邮箱
   * @return JSON 值
   */
  private String inviteValue(long teamId, String email) {
    return jsonSerializer.serializeToString(
        new InviteValueDto(teamId, DigestUtil.sha256Hex(email)));
  }

  /** T1：邀请未注册邮箱成功，邮件投递一次，邀请码值绑定团队与邮箱摘要且 TTL 24 小时。 */
  @Test
  void createInvitationSendsMailAndStoresInvite() {
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    Mockito.when(teamService.isCreator(1L, 1L)).thenReturn(true);
    Mockito.when(userService.findIdByEmail("b@b.com")).thenReturn(null);
    Mockito.when(redisUtil.hasKey(Mockito.anyString())).thenReturn(false);
    Mockito.when(
            redisUtil.setIfAbsent(
                Mockito.anyString(), Mockito.anyString(), Mockito.eq(Duration.ofHours(24))))
        .thenReturn(true);
    inviteService.create(1L, 1L, " B@B.COM ");
    ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
    ArgumentCaptor<String> valueCaptor = ArgumentCaptor.forClass(String.class);
    Mockito.verify(redisUtil)
        .setIfAbsent(keyCaptor.capture(), valueCaptor.capture(), Mockito.eq(Duration.ofHours(24)));
    String code = keyCaptor.getValue().substring("wcow:invite:".length());
    Assertions.assertEquals(8, code.length());
    Assertions.assertTrue(code.matches("^[A-HJ-NP-Z2-9]{8}$"));
    Assertions.assertTrue(valueCaptor.getValue().contains("1"));
    Assertions.assertTrue(valueCaptor.getValue().contains(DigestUtil.sha256Hex("b@b.com")));
    ArgumentCaptor<MailMessage> mailCaptor = ArgumentCaptor.forClass(MailMessage.class);
    Mockito.verify(mailSender).send(mailCaptor.capture());
    Assertions.assertEquals(List.of("b@b.com"), mailCaptor.getValue().to());
    Assertions.assertTrue(mailCaptor.getValue().text().contains("?code=" + code));
    Mockito.verify(redisUtil)
        .set(
            Mockito.eq("wcow:team:invite:1:" + DigestUtil.sha256Hex("b@b.com")),
            Mockito.anyString(),
            Mockito.eq(Duration.ofHours(24)));
  }

  /** T14：非创建者创建邀请返回 404 团队不存在。 */
  @Test
  void nonCreatorCannotCreateInvitation() {
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    Mockito.when(teamService.isCreator(1L, 2L)).thenReturn(false);
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class, () -> inviteService.create(2L, 1L, "b@b.com"));
    Assertions.assertEquals(ErrorCode.NOT_FOUND, exception.getCode());
    Assertions.assertEquals("团队不存在", exception.getMessage());
    Mockito.verifyNoInteractions(mailSender);
  }

  /** T3：被邀请邮箱是创建者返回 409。 */
  @Test
  void creatorEmailReturnsConflict() {
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    Mockito.when(teamService.isCreator(1L, 1L)).thenReturn(true);
    Mockito.when(userService.findIdByEmail("a@b.com")).thenReturn(1L);
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class, () -> inviteService.create(1L, 1L, "a@b.com"));
    Assertions.assertEquals(ErrorCode.CONFLICT, exception.getCode());
    Assertions.assertEquals("用户已是团队成员", exception.getMessage());
    Mockito.verifyNoInteractions(mailSender);
  }

  /** T4：被邀请邮箱是普通成员返回 409。 */
  @Test
  void memberEmailReturnsConflict() {
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    Mockito.when(teamService.isCreator(1L, 1L)).thenReturn(true);
    Mockito.when(userService.findIdByEmail("b@b.com")).thenReturn(2L);
    Mockito.when(teamService.isMember(1L, 2L)).thenReturn(true);
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class, () -> inviteService.create(1L, 1L, "b@b.com"));
    Assertions.assertEquals(ErrorCode.CONFLICT, exception.getCode());
    Assertions.assertEquals("用户已是团队成员", exception.getMessage());
  }

  /** T5：24 小时内重复邀请同一邮箱返回 409。 */
  @Test
  void repeatedInvitationWithinDayReturnsConflict() {
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    Mockito.when(teamService.isCreator(1L, 1L)).thenReturn(true);
    Mockito.when(userService.findIdByEmail("b@b.com")).thenReturn(null);
    Mockito.when(redisUtil.hasKey(Mockito.anyString())).thenReturn(true);
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class, () -> inviteService.create(1L, 1L, "b@b.com"));
    Assertions.assertEquals(ErrorCode.CONFLICT, exception.getCode());
    Assertions.assertEquals("邀请已发送，24 小时内请勿重复邀请", exception.getMessage());
  }

  /** T6：邀请邮件发送失败返回 502 且两条 Redis 记录保留。 */
  @Test
  void mailFailureKeepsRedisRecords() {
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    Mockito.when(teamService.isCreator(1L, 1L)).thenReturn(true);
    Mockito.when(userService.findIdByEmail("b@b.com")).thenReturn(null);
    Mockito.when(redisUtil.hasKey(Mockito.anyString())).thenReturn(false);
    Mockito.when(
            redisUtil.setIfAbsent(
                Mockito.anyString(), Mockito.anyString(), Mockito.eq(Duration.ofHours(24))))
        .thenReturn(true);
    Mockito.doThrow(new PlatformException(ErrorCode.UPSTREAM_ERROR, "邮件发送失败"))
        .when(mailSender)
        .send(Mockito.any(MailMessage.class));
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class, () -> inviteService.create(1L, 1L, "b@b.com"));
    Assertions.assertEquals(ErrorCode.UPSTREAM_ERROR, exception.getCode());
    Assertions.assertEquals("邀请邮件发送失败", exception.getMessage());
    Mockito.verify(redisUtil, Mockito.never()).delete(Mockito.anyString());
  }

  /** T7：邀请码不存在或过期返回 404。 */
  @Test
  void joinWithUnknownCodeReturnsNotFound() {
    Mockito.when(redisUtil.get("wcow:invite:ABCDEFGH")).thenReturn(null);
    PlatformException exception =
        Assertions.assertThrows(PlatformException.class, () -> inviteService.join(2L, "ABCDEFGH"));
    Assertions.assertEquals(ErrorCode.NOT_FOUND, exception.getCode());
  }

  /** T8/T14：登录用户邮箱与邀请邮箱摘要不一致返回 404 邀请码不存在或已过期。 */
  @Test
  void joinWithMismatchedEmailReturnsNotFound() {
    Mockito.when(redisUtil.get("wcow:invite:ABCDEFGH")).thenReturn(inviteValue(1L, "b@b.com"));
    Mockito.when(userService.findEmailById(3L)).thenReturn("c@b.com");
    PlatformException exception =
        Assertions.assertThrows(PlatformException.class, () -> inviteService.join(3L, "ABCDEFGH"));
    Assertions.assertEquals(ErrorCode.NOT_FOUND, exception.getCode());
    Assertions.assertEquals("邀请码不存在或已过期", exception.getMessage());
    Mockito.verify(teamService, Mockito.never()).invalidateMemberCache(Mockito.anyLong());
  }

  /** T9/T10：匹配邮箱用户加入成功，推进版本号并删除邀请码与防重复记录，随后可再次邀请。 */
  @Test
  void joinSuccessDeletesInviteAndDedupeRecords() {
    Mockito.when(redisUtil.get("wcow:invite:ABCDEFGH")).thenReturn(inviteValue(1L, "b@b.com"));
    Mockito.when(userService.findEmailById(2L)).thenReturn("b@b.com");
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    Mockito.when(teamMemberMapper.selectCount(Mockito.any())).thenReturn(0L);
    Mockito.when(teamMemberMapper.insert(Mockito.any(TeamMemberEntity.class))).thenReturn(1);
    TeamMembershipDto membership = inviteService.join(2L, "ABCDEFGH");
    Assertions.assertEquals("1", membership.teamId());
    Assertions.assertEquals("2", membership.userId());
    Assertions.assertEquals(
        List.of("teamId", "userId"),
        Arrays.stream(TeamMembershipDto.class.getRecordComponents())
            .map(component -> component.getName())
            .toList());
    Mockito.verify(redisUtil).delete("wcow:invite:ABCDEFGH");
    Mockito.verify(redisUtil).delete("wcow:team:invite:1:" + DigestUtil.sha256Hex("b@b.com"));
    Mockito.verify(teamMemberMapper).insert(Mockito.any(TeamMemberEntity.class));
    Mockito.verify(teamService, Mockito.times(1)).invalidateMemberCache(1L);
    org.mockito.InOrder inOrder = Mockito.inOrder(teamMemberMapper, teamService, redisUtil);
    inOrder.verify(teamMemberMapper).insert(Mockito.any(TeamMemberEntity.class));
    inOrder.verify(teamService).invalidateMemberCache(1L);
    inOrder.verify(redisUtil).delete("wcow:invite:ABCDEFGH");
    inOrder.verify(redisUtil).delete("wcow:team:invite:1:" + DigestUtil.sha256Hex("b@b.com"));

    Mockito.when(teamService.isCreator(1L, 1L)).thenReturn(true);
    Mockito.when(userService.findIdByEmail("b@b.com")).thenReturn(2L);
    Mockito.when(teamService.isMember(1L, 2L)).thenReturn(false);
    Mockito.when(redisUtil.hasKey(Mockito.anyString())).thenReturn(false);
    Mockito.when(
            redisUtil.setIfAbsent(
                Mockito.anyString(), Mockito.anyString(), Mockito.eq(Duration.ofHours(24))))
        .thenReturn(true);
    inviteService.create(1L, 1L, "b@b.com");
    Mockito.verify(mailSender, Mockito.times(1)).send(Mockito.any(MailMessage.class));
  }

  /** T11：创建者使用自己邀请码加入返回 409。 */
  @Test
  void creatorCannotJoinOwnTeam() {
    Mockito.when(redisUtil.get("wcow:invite:ABCDEFGH")).thenReturn(inviteValue(1L, "a@b.com"));
    Mockito.when(userService.findEmailById(1L)).thenReturn("a@b.com");
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    PlatformException exception =
        Assertions.assertThrows(PlatformException.class, () -> inviteService.join(1L, "ABCDEFGH"));
    Assertions.assertEquals(ErrorCode.CONFLICT, exception.getCode());
    Assertions.assertEquals("创建者无需加入团队", exception.getMessage());
    Mockito.verify(teamService, Mockito.never()).invalidateMemberCache(Mockito.anyLong());
  }

  /** 已是成员重复加入返回 409。 */
  @Test
  void existingMemberCannotJoinAgain() {
    Mockito.when(redisUtil.get("wcow:invite:ABCDEFGH")).thenReturn(inviteValue(1L, "b@b.com"));
    Mockito.when(userService.findEmailById(2L)).thenReturn("b@b.com");
    Mockito.when(teamMapper.selectById(1L)).thenReturn(team(1L, 1L));
    Mockito.when(teamMemberMapper.selectCount(Mockito.any())).thenReturn(1L);
    PlatformException exception =
        Assertions.assertThrows(PlatformException.class, () -> inviteService.join(2L, "ABCDEFGH"));
    Assertions.assertEquals(ErrorCode.CONFLICT, exception.getCode());
    Assertions.assertEquals("已是团队成员", exception.getMessage());
    Mockito.verify(teamService, Mockito.never()).invalidateMemberCache(Mockito.anyLong());
  }
}
