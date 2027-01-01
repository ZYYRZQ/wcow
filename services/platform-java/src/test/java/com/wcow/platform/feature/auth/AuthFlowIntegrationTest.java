package com.wcow.platform.feature.auth;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wcow.platform.common.mail.IMailSender;
import com.wcow.platform.common.mail.MailMessage;
import com.wcow.platform.common.serialization.JsonSerializer;
import com.wcow.platform.common.util.RedisUtil;
import com.wcow.platform.feature.audit.AuditLogEntity;
import com.wcow.platform.feature.audit.AuditLogMapper;
import com.wcow.platform.feature.audit.AuditLogService;
import com.wcow.platform.feature.audit.AuditPendingConsumer;
import com.wcow.platform.feature.email.api.EmailCodeScene;
import com.wcow.platform.feature.email.api.IEmailCodeService;
import com.wcow.platform.feature.project.ProjectController;
import com.wcow.platform.feature.project.ProjectService;
import com.wcow.platform.feature.project.api.IProjectService;
import com.wcow.platform.feature.project.dto.ProjectCreateDto;
import com.wcow.platform.feature.project.dto.ProjectDto;
import com.wcow.platform.feature.team.InviteService;
import com.wcow.platform.feature.team.TeamController;
import com.wcow.platform.feature.team.TeamEntity;
import com.wcow.platform.feature.team.TeamMapper;
import com.wcow.platform.feature.team.TeamMemberEntity;
import com.wcow.platform.feature.team.TeamMemberMapper;
import com.wcow.platform.feature.team.TeamService;
import com.wcow.platform.feature.user.UserController;
import com.wcow.platform.feature.user.UserEntity;
import com.wcow.platform.feature.user.UserMapper;
import com.wcow.platform.feature.user.UserService;
import com.wcow.platform.web.PlatformExceptionHandler;
import com.wcow.platform.web.TraceContextWebFilter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * 注册、登录与鉴权链路集成测试。
 *
 * <p>使用 Map 模拟 Redis、内存仓储模拟数据库，验证注册 → 登录 → 携令牌访问团队列表的完整 WebFlux 链路， 登录密码错误返回 400，邀请邮件投递与加入团队返回 201
 * 空响应体，登录审计缓冲经消费者落库，以及移除成员后被移除者旧 JWT 返回 404 团队不存在。
 */
class AuthFlowIntegrationTest {

  /** 测试用 access 密钥。 */
  private static final String ACCESS_SECRET = "0123456789abcdef0123456789abcdef-access";

  /** 测试用 refresh 密钥。 */
  private static final String REFRESH_SECRET = "abcdef0123456789abcdef0123456789-refresh";

  /** 用于解析登录响应与断言结果。 */
  private final JsonMapper mapper = JsonMapper.builder().build();

  /**
   * 测试夹具，持有测试客户端、当前登录邮箱引用、已发送邮件、审计消费者与落库记录。
   *
   * @param client WebTestClient 实例
   * @param loginEmail 当前登录请求使用的邮箱
   * @param sentMails 已发送邮件列表
   * @param auditConsumer 审计消费者
   * @param auditLogs 审计落库记录列表
   */
  private record Fixture(
      WebTestClient client,
      AtomicReference<String> loginEmail,
      List<MailMessage> sentMails,
      AuditPendingConsumer auditConsumer,
      List<AuditLogEntity> auditLogs) {}

  /**
   * 构建完整测试夹具。
   *
   * @return 测试夹具
   */
  @SuppressWarnings("unchecked")
  private Fixture createFixture() {
    JwtProperties properties = new JwtProperties();
    properties.getAccess().setSecret(ACCESS_SECRET);
    properties.getAccess().setTtl(3600);
    properties.getRefresh().setSecret(REFRESH_SECRET);
    properties.getRefresh().setTtl(604800);
    JwtUtil jwtUtil = new JwtUtil(properties);
    JsonSerializer jsonSerializer = JsonSerializer.create(JsonSerializer.defaultMapper());

    // 内存 Redis：字符串存储、集合存储与审计缓冲 LIST
    Map<String, String> redisStore = new ConcurrentHashMap<>();
    Map<String, Set<String>> redisSets = new ConcurrentHashMap<>();
    List<String> auditPending = Collections.synchronizedList(new ArrayList<>());
    RedisUtil redisUtil = Mockito.mock(RedisUtil.class);
    Mockito.when(redisUtil.get(Mockito.anyString()))
        .thenAnswer(invocation -> redisStore.get(invocation.getArgument(0)));
    Mockito.doAnswer(
            invocation -> {
              redisStore.put(invocation.getArgument(0), invocation.getArgument(1));
              return null;
            })
        .when(redisUtil)
        .set(Mockito.anyString(), Mockito.anyString(), Mockito.any(Duration.class));
    Mockito.when(
            redisUtil.setIfAbsent(
                Mockito.anyString(), Mockito.anyString(), Mockito.any(Duration.class)))
        .thenAnswer(
            invocation ->
                redisStore.putIfAbsent(invocation.getArgument(0), invocation.getArgument(1))
                    == null);
    Mockito.when(redisUtil.increment(Mockito.anyString()))
        .thenAnswer(
            invocation -> {
              String key = invocation.getArgument(0);
              long next = Long.parseLong(redisStore.getOrDefault(key, "0")) + 1;
              redisStore.put(key, Long.toString(next));
              return next;
            });
    Mockito.when(redisUtil.hasKey(Mockito.anyString()))
        .thenAnswer(
            invocation ->
                redisStore.containsKey(invocation.getArgument(0))
                    || redisSets.containsKey(invocation.getArgument(0)));
    Mockito.when(redisUtil.sAdd(Mockito.anyString(), Mockito.any(String[].class)))
        .thenAnswer(
            invocation -> {
              Object[] raw = invocation.getRawArguments();
              String key = (String) raw[0];
              String[] values = (String[]) raw[1];
              Set<String> set =
                  redisSets.computeIfAbsent(key, ignored -> ConcurrentHashMap.newKeySet());
              set.addAll(Arrays.asList(values));
              return (long) values.length;
            });
    Mockito.when(redisUtil.sIsMember(Mockito.anyString(), Mockito.anyString()))
        .thenAnswer(
            invocation -> {
              Set<String> set = redisSets.getOrDefault(invocation.getArgument(0), Set.of());
              return set.contains(invocation.<String>getArgument(1));
            });
    Mockito.when(redisUtil.expire(Mockito.anyString(), Mockito.any(Duration.class)))
        .thenReturn(true);
    Mockito.when(redisUtil.delete(Mockito.anyString()))
        .thenAnswer(
            invocation -> {
              String key = invocation.getArgument(0);
              boolean removed = redisStore.remove(key) != null;
              redisSets.remove(key);
              return removed;
            });
    Mockito.when(redisUtil.scan(Mockito.anyString())).thenReturn(Set.of());
    Mockito.when(redisUtil.rPush(Mockito.anyString(), Mockito.anyString()))
        .thenAnswer(
            invocation -> {
              auditPending.add(invocation.getArgument(1));
              return (long) auditPending.size();
            });
    Mockito.when(redisUtil.lRange(Mockito.anyString(), Mockito.anyLong(), Mockito.anyLong()))
        .thenAnswer(
            invocation -> {
              long start = invocation.getArgument(1);
              long end = invocation.getArgument(2);
              int from = (int) Math.max(0, start);
              int to = (int) Math.min(auditPending.size() - 1, end);
              if (from > to) {
                return List.of();
              }
              return List.copyOf(auditPending.subList(from, to + 1));
            });
    Mockito.when(redisUtil.lTrim(Mockito.anyString(), Mockito.anyLong(), Mockito.anyLong()))
        .thenAnswer(
            invocation -> {
              int from = (int) Math.max(0, (long) invocation.getArgument(1));
              if (from >= auditPending.size()) {
                auditPending.clear();
              } else {
                List<String> remain =
                    new ArrayList<>(auditPending.subList(from, auditPending.size()));
                auditPending.clear();
                auditPending.addAll(remain);
              }
              return true;
            });

    // 内存用户表：按邮箱与 id 存储，注册时递增分配 id
    UserMapper userMapper = Mockito.mock(UserMapper.class);
    Map<String, UserEntity> usersByEmail = new ConcurrentHashMap<>();
    Map<Long, UserEntity> usersById = new ConcurrentHashMap<>();
    AtomicLong userIds = new AtomicLong();
    Mockito.when(userMapper.insert(Mockito.any(UserEntity.class)))
        .thenAnswer(
            invocation -> {
              UserEntity entity = invocation.getArgument(0);
              entity.setId(userIds.incrementAndGet());
              usersByEmail.put(entity.getEmail(), entity);
              usersById.put(entity.getId(), entity);
              return 1;
            });
    AtomicReference<String> loginEmail = new AtomicReference<>();
    Mockito.when(userMapper.selectOne(Mockito.any()))
        .thenAnswer(
            invocation -> {
              String email = loginEmail.get();
              return email == null ? null : usersByEmail.get(email);
            });
    Mockito.when(userMapper.selectById(Mockito.any()))
        .thenAnswer(invocation -> usersById.get((Long) invocation.getArgument(0)));

    // 内存团队表与成员表
    TeamMapper teamMapper = Mockito.mock(TeamMapper.class);
    Map<Long, TeamEntity> teams = new ConcurrentHashMap<>();
    AtomicLong teamIds = new AtomicLong();
    Mockito.when(teamMapper.insert(Mockito.any(TeamEntity.class)))
        .thenAnswer(
            invocation -> {
              TeamEntity entity = invocation.getArgument(0);
              entity.setId(teamIds.incrementAndGet());
              teams.put(entity.getId(), entity);
              return 1;
            });
    Mockito.when(teamMapper.selectById(Mockito.any()))
        .thenAnswer(
            invocation ->
                teams.get(Long.valueOf(String.valueOf((Object) invocation.getArgument(0)))));
    Mockito.doReturn(new Page<TeamEntity>(1, 10))
        .when(teamMapper)
        .selectPage(Mockito.any(), Mockito.any());

    TeamMemberMapper teamMemberMapper = Mockito.mock(TeamMemberMapper.class);
    Set<String> memberKeys = ConcurrentHashMap.newKeySet();
    Mockito.when(teamMemberMapper.selectCount(Mockito.any()))
        .thenAnswer(invocation -> (long) memberKeys.size());
    Mockito.when(teamMemberMapper.insert(Mockito.any(TeamMemberEntity.class)))
        .thenAnswer(
            invocation -> {
              TeamMemberEntity entity = invocation.getArgument(0);
              memberKeys.add(entity.getTeamId() + ":" + entity.getUserId());
              return 1;
            });
    Mockito.when(teamMemberMapper.selectList(Mockito.any()))
        .thenAnswer(
            invocation -> {
              List<TeamMemberEntity> result = new ArrayList<>();
              for (String key : memberKeys) {
                String[] parts = key.split(":");
                TeamMemberEntity entity = new TeamMemberEntity();
                entity.setTeamId(Long.parseLong(parts[0]));
                entity.setUserId(Long.parseLong(parts[1]));
                result.add(entity);
              }
              return result;
            });
    Mockito.when(teamMemberMapper.delete(Mockito.any()))
        .thenAnswer(
            invocation -> {
              int removed = memberKeys.size();
              memberKeys.clear();
              return removed;
            });

    IProjectService projectCleanupService = Mockito.mock(IProjectService.class);
    ProjectService projectService = Mockito.mock(ProjectService.class);
    Mockito.when(projectService.create(Mockito.eq(1L), Mockito.any(ProjectCreateDto.class)))
        .thenReturn(new ProjectDto("1", "proj", "1", null, "2026-12-31T00:00:00Z"));

    IEmailCodeService emailCodeService = Mockito.mock(IEmailCodeService.class);
    Mockito.when(
            emailCodeService.verify(
                Mockito.anyString(), Mockito.anyString(), Mockito.eq(EmailCodeScene.REGISTER)))
        .thenReturn(true);
    List<MailMessage> sentMails = Collections.synchronizedList(new ArrayList<>());
    IMailSender mailSender = Mockito.mock(IMailSender.class);
    Mockito.doAnswer(
            invocation -> {
              sentMails.add(invocation.getArgument(0));
              return null;
            })
        .when(mailSender)
        .send(Mockito.any(MailMessage.class));

    AuditLogMapper auditLogMapper = Mockito.mock(AuditLogMapper.class);
    List<AuditLogEntity> auditLogs = Collections.synchronizedList(new ArrayList<>());
    Mockito.when(auditLogMapper.insert(Mockito.any(AuditLogEntity.class)))
        .thenAnswer(
            invocation -> {
              auditLogs.add(invocation.getArgument(0));
              return 1;
            });
    AuditLogService auditLogService = new AuditLogService(redisUtil, jsonSerializer);
    AuditPendingConsumer auditConsumer =
        new AuditPendingConsumer(redisUtil, jsonSerializer, auditLogMapper);

    UserService userService =
        new UserService(userMapper, emailCodeService, mailSender, auditLogService, jsonSerializer);
    SessionService sessionService = new SessionService(jwtUtil, properties, redisUtil);
    TeamService teamService =
        new TeamService(
            teamMapper, teamMemberMapper, projectCleanupService, redisUtil, jsonSerializer);
    InviteService inviteService =
        new InviteService(
            teamService,
            teamMapper,
            teamMemberMapper,
            redisUtil,
            userService,
            mailSender,
            jsonSerializer,
            "http://localhost:3000/invite");
    AuthWebFilter authWebFilter = new AuthWebFilter(sessionService, jwtUtil, properties, mapper);
    WebTestClient client =
        WebTestClient.bindToController(
                new UserController(userService),
                new SessionController(
                    properties, sessionService, userService, auditLogService, jsonSerializer),
                new TeamController(teamService, inviteService),
                new ProjectController(projectService, teamService))
            .controllerAdvice(new PlatformExceptionHandler())
            .webFilter(new TraceContextWebFilter())
            .webFilter(authWebFilter)
            .build();
    return new Fixture(client, loginEmail, sentMails, auditConsumer, auditLogs);
  }

  /**
   * 注册测试用户并返回 Location 响应头。
   *
   * @param client WebTestClient 实例
   * @param email 邮箱
   * @param displayName 显示名称
   * @return 注册成功返回的 Location 响应头
   */
  private String registerUser(WebTestClient client, String email, String displayName) {
    EntityExchangeResult<Void> result =
        client
            .post()
            .uri("/users")
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(
                "{\"email\":\""
                    + email
                    + "\",\"password\":\"password1\",\"displayName\":\""
                    + displayName
                    + "\",\"code\":\"123456\"}")
            .exchange()
            .expectStatus()
            .isCreated()
            .expectBody()
            .isEmpty();
    String location = result.getResponseHeaders().getFirst("Location");
    Assertions.assertNotNull(location);
    return location;
  }

  /**
   * 登录并返回响应体映射。
   *
   * @param fixture 测试夹具
   * @param email 邮箱
   * @return 登录响应体
   */
  @SuppressWarnings("unchecked")
  private Map<String, Object> login(Fixture fixture, String email) {
    fixture.loginEmail().set(email);
    WebTestClient client = fixture.client();
    byte[] body =
        client
            .post()
            .uri("/sessions")
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue("{\"email\":\"" + email + "\",\"password\":\"password1\"}")
            .exchange()
            .expectStatus()
            .isCreated()
            .expectHeader()
            .valueEquals("Location", "/api/sessions/current")
            .expectBody()
            .returnResult()
            .getResponseBody();
    return mapper.readValue(body, Map.class);
  }

  /**
   * 创建团队并返回 Location 响应头中的团队 id。
   *
   * @param fixture 测试夹具
   * @param accessToken 创建者 access 令牌
   * @param name 团队名称
   * @return 团队 id
   */
  private String createTeam(Fixture fixture, String accessToken, String name) {
    EntityExchangeResult<Void> result =
        fixture
            .client()
            .post()
            .uri("/teams")
            .header("Authorization", "Bearer " + accessToken)
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .bodyValue("name=" + name)
            .exchange()
            .expectStatus()
            .isCreated()
            .expectBody()
            .isEmpty();
    String location = result.getResponseHeaders().getFirst("Location");
    Assertions.assertNotNull(location);
    return location.substring(location.lastIndexOf('/') + 1);
  }

  /**
   * 从已发送邮件中提取最近一封邀请邮件的邀请码。
   *
   * @param fixture 测试夹具
   * @return 8 位邀请码
   */
  private String latestInviteCode(Fixture fixture) {
    MailMessage mail =
        fixture.sentMails().stream()
            .filter(item -> "你被邀请加入 wcow 团队".equals(item.subject()))
            .reduce((first, second) -> second)
            .orElseThrow();
    Matcher matcher = Pattern.compile("\\?code=([A-HJ-NP-Z2-9]{8})").matcher(mail.text());
    Assertions.assertTrue(matcher.find(), mail.text());
    return matcher.group(1);
  }

  /** R3/S2/L2：注册 → 登录 → 携令牌 GET 团队列表返回 200 空列表，且响应仅含必需字段。 */
  @Test
  @SuppressWarnings("unchecked")
  void registerLoginAndListTeams() {
    Fixture fixture = createFixture();
    String registerLocation = registerUser(fixture.client(), "a@b.com", "alice");
    Assertions.assertEquals("/api/users/1", registerLocation);
    Map<String, Object> loginBody = login(fixture, "a@b.com");
    Assertions.assertEquals(Set.of("accessToken", "refreshToken"), loginBody.keySet());
    Assertions.assertNotNull(loginBody.get("accessToken"));
    Assertions.assertNotNull(loginBody.get("refreshToken"));
    Assertions.assertFalse(loginBody.containsKey("id"));
    Assertions.assertFalse(loginBody.containsKey("expiresAt"));
    String accessToken = String.valueOf(loginBody.get("accessToken"));
    byte[] teamsBody =
        fixture
            .client()
            .get()
            .uri("/teams")
            .header("Authorization", "Bearer " + accessToken)
            .exchange()
            .expectStatus()
            .isOk()
            .expectBody()
            .jsonPath("$.total")
            .isEqualTo("0")
            .jsonPath("$.list")
            .isEmpty()
            .jsonPath("$.totalPages")
            .doesNotExist()
            .returnResult()
            .getResponseBody();
    Map<String, Object> teams = mapper.readValue(teamsBody, Map.class);
    Assertions.assertEquals(Set.of("total", "list"), teams.keySet());
  }

  /** T6：登录成功写入审计缓冲，消费者 flush 后 audit_logs 新增 auth.login 记录。 */
  @Test
  void loginAuditFlushesToAuditLogs() {
    Fixture fixture = createFixture();
    registerUser(fixture.client(), "a@b.com", "alice");
    login(fixture, "a@b.com");
    fixture.auditConsumer().flush();
    Assertions.assertTrue(
        fixture.auditLogs().stream()
            .anyMatch(
                item ->
                    "auth.login".equals(item.getAction())
                        && item.getActorId() == 1L
                        && item.getResult() == 0
                        && item.getTraceId() != null
                        && item.getTraceId().length() == 32));
  }

  /** T15/S3：免鉴权 PATCH /sessions/current（merge-patch）返回 200 新令牌对，响应仅含两字段。 */
  @Test
  @SuppressWarnings("unchecked")
  void refreshSessionWithoutAuthorizationReturnsNewTokens() {
    Fixture fixture = createFixture();
    registerUser(fixture.client(), "a@b.com", "alice");
    Map<String, Object> loginBody = login(fixture, "a@b.com");
    String refreshToken = String.valueOf(loginBody.get("refreshToken"));
    byte[] refreshBody =
        fixture
            .client()
            .patch()
            .uri("/sessions/current")
            .contentType(MediaType.valueOf("application/merge-patch+json"))
            .bodyValue("{\"refreshToken\":\"" + refreshToken + "\"}")
            .exchange()
            .expectStatus()
            .isOk()
            .expectBody()
            .jsonPath("$.accessToken")
            .isNotEmpty()
            .jsonPath("$.refreshToken")
            .isNotEmpty()
            .jsonPath("$.id")
            .doesNotExist()
            .jsonPath("$.expiresAt")
            .doesNotExist()
            .returnResult()
            .getResponseBody();
    Map<String, Object> body = mapper.readValue(refreshBody, Map.class);
    Assertions.assertEquals(Set.of("accessToken", "refreshToken"), body.keySet());
  }

  /** T11/R4：登录密码错误返回 400 且仅返回 message 字段。 */
  @Test
  void loginWithWrongPasswordReturnsBadRequest() {
    Fixture fixture = createFixture();
    registerUser(fixture.client(), "a@b.com", "alice");
    fixture
        .client()
        .post()
        .uri("/sessions")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"email\":\"a@b.com\",\"password\":\"wrongpass1\"}")
        .exchange()
        .expectStatus()
        .isBadRequest()
        .expectHeader()
        .contentType(MediaType.APPLICATION_JSON)
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("邮箱或密码错误");
  }

  /** T8：受保护路径携带非法令牌返回 401 未登录。 */
  @Test
  void malformedTokenReturnsUnauthenticated() {
    Fixture fixture = createFixture();
    fixture
        .client()
        .get()
        .uri("/teams")
        .header("Authorization", "Bearer malformed-token")
        .exchange()
        .expectStatus()
        .isUnauthorized()
        .expectHeader()
        .contentType(MediaType.APPLICATION_JSON)
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("未登录");
  }

  /** T9：登出后旧 accessToken 访问受保护路径返回 403 登录过期。 */
  @Test
  void logoutOldTokenReturnsLoginExpired() {
    Fixture fixture = createFixture();
    registerUser(fixture.client(), "a@b.com", "alice");
    String accessToken = String.valueOf(login(fixture, "a@b.com").get("accessToken"));
    fixture
        .client()
        .delete()
        .uri("/sessions/current")
        .header("Authorization", "Bearer " + accessToken)
        .exchange()
        .expectStatus()
        .isNoContent();
    fixture
        .client()
        .get()
        .uri("/teams")
        .header("Authorization", "Bearer " + accessToken)
        .exchange()
        .expectStatus()
        .isEqualTo(403)
        .expectHeader()
        .contentType(MediaType.APPLICATION_JSON)
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("登录过期");
  }

  /** I6/I7：创建邀请返回 201 空响应体与团队 Location，邮件携带邀请码，匹配邮箱用户加入返回 201 空响应体。 */
  @Test
  void invitationMailAndMembershipFlow() {
    Fixture fixture = createFixture();
    registerUser(fixture.client(), "a@b.com", "alice");
    registerUser(fixture.client(), "b@b.com", "bob");
    String aliceToken = String.valueOf(login(fixture, "a@b.com").get("accessToken"));
    String bobToken = String.valueOf(login(fixture, "b@b.com").get("accessToken"));
    String teamId = createTeam(fixture, aliceToken, "team-a");

    fixture
        .client()
        .post()
        .uri("/teams/" + teamId + "/invitations")
        .header("Authorization", "Bearer " + aliceToken)
        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .bodyValue("email=b@b.com")
        .exchange()
        .expectStatus()
        .isCreated()
        .expectHeader()
        .valueEquals("Location", "/api/teams/" + teamId)
        .expectBody()
        .isEmpty();
    String code = latestInviteCode(fixture);
    Assertions.assertEquals(8, code.length());

    EntityExchangeResult<Void> membershipResult =
        fixture
            .client()
            .post()
            .uri("/team-memberships")
            .header("Authorization", "Bearer " + bobToken)
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .bodyValue("code=" + code)
            .exchange()
            .expectStatus()
            .isCreated()
            .expectBody()
            .isEmpty();
    Assertions.assertEquals(
        "/api/teams/" + teamId + "/members/2",
        membershipResult.getResponseHeaders().getFirst("Location"));
  }

  /** T25：创建团队、PATCH 团队、创建项目与 DELETE 团队的状态码与响应体符合响应规范。 */
  @Test
  void operationResponsesFollowSpecification() {
    Fixture fixture = createFixture();
    registerUser(fixture.client(), "a@b.com", "alice");
    String aliceToken = String.valueOf(login(fixture, "a@b.com").get("accessToken"));
    String teamId = createTeam(fixture, aliceToken, "team-a");

    fixture
        .client()
        .patch()
        .uri("/teams/" + teamId)
        .header("Authorization", "Bearer " + aliceToken)
        .contentType(MediaType.valueOf("application/merge-patch+json"))
        .bodyValue("{\"name\":\"renamed\"}")
        .exchange()
        .expectStatus()
        .isNoContent()
        .expectBody()
        .isEmpty();

    fixture
        .client()
        .get()
        .uri("/teams/" + teamId)
        .header("Authorization", "Bearer " + aliceToken)
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.name")
        .isEqualTo("renamed");

    fixture
        .client()
        .post()
        .uri("/projects")
        .header("Authorization", "Bearer " + aliceToken)
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"name\":\"proj\",\"teamId\":\"" + teamId + "\"}")
        .exchange()
        .expectStatus()
        .isCreated()
        .expectHeader()
        .valueEquals("Location", "/api/projects/1")
        .expectBody()
        .isEmpty();

    fixture
        .client()
        .delete()
        .uri("/teams/" + teamId)
        .header("Authorization", "Bearer " + aliceToken)
        .exchange()
        .expectStatus()
        .isNoContent()
        .expectBody()
        .isEmpty();
  }

  /** T4/T15：双用户建团队 → 邀请加入 → 创建者移除成员 → 被移除者访问团队返回 404 团队不存在。 */
  @Test
  void removedMemberOldJwtGetsNotFound() {
    Fixture fixture = createFixture();
    registerUser(fixture.client(), "a@b.com", "alice");
    registerUser(fixture.client(), "b@b.com", "bob");
    String aliceToken = String.valueOf(login(fixture, "a@b.com").get("accessToken"));
    String bobToken = String.valueOf(login(fixture, "b@b.com").get("accessToken"));
    String teamId = createTeam(fixture, aliceToken, "team-a");

    fixture
        .client()
        .post()
        .uri("/teams/" + teamId + "/invitations")
        .header("Authorization", "Bearer " + aliceToken)
        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .bodyValue("email=b@b.com")
        .exchange()
        .expectStatus()
        .isCreated();
    String code = latestInviteCode(fixture);

    fixture
        .client()
        .post()
        .uri("/team-memberships")
        .header("Authorization", "Bearer " + bobToken)
        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .bodyValue("code=" + code)
        .exchange()
        .expectStatus()
        .isCreated();

    fixture
        .client()
        .delete()
        .uri("/teams/" + teamId + "/members/2")
        .header("Authorization", "Bearer " + aliceToken)
        .exchange()
        .expectStatus()
        .isNoContent();

    fixture
        .client()
        .get()
        .uri("/teams/" + teamId)
        .header("Authorization", "Bearer " + bobToken)
        .exchange()
        .expectStatus()
        .isNotFound()
        .expectHeader()
        .contentType(MediaType.APPLICATION_JSON)
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("团队不存在");
  }
}
