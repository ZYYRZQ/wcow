package com.wcow.platform.feature.auth;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * 注册、登录与鉴权链路集成测试。
 *
 * <p>使用 Map 模拟 Redis、内存仓储模拟数据库，验证注册 → 登录 → 携令牌访问团队列表的完整 WebFlux 链路， 登录密码错误返回
 * 401，邀请码保留响应体，注册、创建团队、加入团队与创建项目返回 201 空响应体，PATCH 与 DELETE 返回 204，以及移除成员后被移除者旧 JWT 立即 403。
 */
class AuthFlowIntegrationTest {

  /** 测试用 access 密钥。 */
  private static final String ACCESS_SECRET = "0123456789abcdef0123456789abcdef-access";

  /** 测试用 refresh 密钥。 */
  private static final String REFRESH_SECRET = "abcdef0123456789abcdef0123456789-refresh";

  /** 用于解析登录响应与断言结果。 */
  private final JsonMapper mapper = JsonMapper.builder().build();

  /**
   * 测试夹具，持有测试客户端与当前登录邮箱引用。
   *
   * @param client WebTestClient 实例
   * @param loginEmail 当前登录请求使用的邮箱
   */
  private record Fixture(WebTestClient client, AtomicReference<String> loginEmail) {}

  /**
   * 构建完整测试夹具。
   *
   * @return 测试夹具
   */
  @SuppressWarnings({"unchecked", "rawtypes"})
  private Fixture createFixture() {
    JwtProperties properties = new JwtProperties();
    properties.getAccess().setSecret(ACCESS_SECRET);
    properties.getAccess().setTtl(3600);
    properties.getRefresh().setSecret(REFRESH_SECRET);
    properties.getRefresh().setTtl(604800);
    JwtUtil jwtUtil = new JwtUtil(properties, mapper);

    // 内存 Redis：字符串存储与集合存储，覆盖会话版本、邀请码与团队成员缓存
    Map<String, String> redisStore = new ConcurrentHashMap<>();
    Map<String, Set<String>> redisSets = new ConcurrentHashMap<>();
    StringRedisTemplate redisTemplate = Mockito.mock(StringRedisTemplate.class);
    ValueOperations<String, String> valueOperations = Mockito.mock(ValueOperations.class);
    SetOperations<String, String> setOperations = Mockito.mock(SetOperations.class);
    Cursor<String> emptyCursor = Mockito.mock(Cursor.class);
    Mockito.when(emptyCursor.hasNext()).thenReturn(false);
    Mockito.when(redisTemplate.scan(Mockito.any(ScanOptions.class))).thenReturn(emptyCursor);
    Mockito.when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    Mockito.when(redisTemplate.opsForSet()).thenReturn(setOperations);
    Mockito.when(valueOperations.get(Mockito.anyString()))
        .thenAnswer(invocation -> redisStore.get(invocation.getArgument(0)));
    Mockito.doAnswer(
            invocation -> {
              redisStore.put(invocation.getArgument(0), invocation.getArgument(1));
              return null;
            })
        .when(valueOperations)
        .set(Mockito.anyString(), Mockito.anyString(), Mockito.any(Duration.class));
    Mockito.when(
            valueOperations.setIfAbsent(
                Mockito.anyString(), Mockito.anyString(), Mockito.any(Duration.class)))
        .thenAnswer(
            invocation ->
                redisStore.putIfAbsent(invocation.getArgument(0), invocation.getArgument(1))
                    == null);
    Mockito.when(valueOperations.increment(Mockito.anyString()))
        .thenAnswer(
            invocation -> {
              String key = invocation.getArgument(0);
              long next = Long.parseLong(redisStore.getOrDefault(key, "0")) + 1;
              redisStore.put(key, Long.toString(next));
              return next;
            });
    Mockito.when(redisTemplate.hasKey(Mockito.anyString()))
        .thenAnswer(
            invocation ->
                redisStore.containsKey(invocation.getArgument(0))
                    || redisSets.containsKey(invocation.getArgument(0)));
    Mockito.doAnswer(
            invocation -> {
              Set<String> set =
                  redisSets.computeIfAbsent(
                      invocation.getArgument(0), key -> ConcurrentHashMap.newKeySet());
              int added = 0;
              for (Object arg : invocation.getArguments()) {
                if (arg instanceof String[] array) {
                  set.addAll(Arrays.asList(array));
                  added += array.length;
                } else if (arg instanceof String text) {
                  set.add(text);
                  added++;
                }
              }
              return (long) added;
            })
        .when(setOperations)
        .add(Mockito.anyString(), Mockito.any(String[].class));
    Mockito.when(setOperations.isMember(Mockito.anyString(), Mockito.anyString()))
        .thenAnswer(
            invocation -> {
              Set<String> set = redisSets.getOrDefault(invocation.getArgument(0), Set.of());
              return set.contains(invocation.<String>getArgument(1));
            });
    Mockito.when(redisTemplate.expire(Mockito.anyString(), Mockito.any(Duration.class)))
        .thenReturn(true);
    Mockito.when(redisTemplate.delete(Mockito.anyString()))
        .thenAnswer(
            invocation -> {
              String key = invocation.getArgument(0);
              boolean removed = redisStore.remove(key) != null;
              redisSets.remove(key);
              return removed;
            });

    // 内存用户表：按邮箱存储，注册时递增分配 id
    UserMapper userMapper = Mockito.mock(UserMapper.class);
    Map<String, UserEntity> usersByEmail = new ConcurrentHashMap<>();
    AtomicLong userIds = new AtomicLong();
    Mockito.when(userMapper.insert(Mockito.any(UserEntity.class)))
        .thenAnswer(
            invocation -> {
              UserEntity entity = invocation.getArgument(0);
              entity.setId(userIds.incrementAndGet());
              usersByEmail.put(entity.getEmail(), entity);
              return 1;
            });
    AtomicReference<String> loginEmail = new AtomicReference<>();
    Mockito.when(userMapper.selectOne(Mockito.any()))
        .thenAnswer(
            invocation -> {
              String email = loginEmail.get();
              return email == null ? null : usersByEmail.get(email);
            });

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
        .thenAnswer(invocation -> memberKeys.isEmpty() ? 0L : 1L);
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

    UserService userService = new UserService(userMapper);
    SessionService sessionService = new SessionService(jwtUtil, properties, redisTemplate);
    TeamService teamService =
        new TeamService(teamMapper, teamMemberMapper, projectCleanupService, redisTemplate);
    InviteService inviteService =
        new InviteService(teamService, teamMapper, teamMemberMapper, redisTemplate);
    AuthWebFilter authWebFilter = new AuthWebFilter(sessionService, jwtUtil, properties, mapper);
    WebTestClient client =
        WebTestClient.bindToController(
                new UserController(userService),
                new SessionController(properties, sessionService, userService),
                new TeamController(teamService, inviteService),
                new ProjectController(projectService, teamService))
            .controllerAdvice(new PlatformExceptionHandler())
            .webFilter(new TraceContextWebFilter())
            .webFilter(authWebFilter)
            .build();
    return new Fixture(client, loginEmail);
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
                    + "\"}")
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
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue("{\"name\":\"" + name + "\"}")
            .exchange()
            .expectStatus()
            .isCreated()
            .expectBody()
            .isEmpty();
    String location = result.getResponseHeaders().getFirst("Location");
    Assertions.assertNotNull(location);
    return location.substring(location.lastIndexOf('/') + 1);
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

  /** R4：登录密码错误返回 401 且仅返回 message 字段。 */
  @Test
  void loginWithWrongPasswordReturnsUnauthenticated() {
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
        .isUnauthorized()
        .expectHeader()
        .contentType(MediaType.APPLICATION_JSON)
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("邮箱或密码错误");
  }

  /** I6/I7：创建邀请码响应仅含 code、expiresAt，加入团队返回 201 空响应体与 Location。 */
  @Test
  @SuppressWarnings("unchecked")
  void invitationAndMembershipResponsesContainMinimalFields() {
    Fixture fixture = createFixture();
    registerUser(fixture.client(), "a@b.com", "alice");
    registerUser(fixture.client(), "b@b.com", "bob");
    String aliceToken = String.valueOf(login(fixture, "a@b.com").get("accessToken"));
    String bobToken = String.valueOf(login(fixture, "b@b.com").get("accessToken"));
    String teamId = createTeam(fixture, aliceToken, "team-a");

    EntityExchangeResult<byte[]> invitationResult =
        fixture
            .client()
            .post()
            .uri("/teams/" + teamId + "/invitations")
            .header("Authorization", "Bearer " + aliceToken)
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue("{}")
            .exchange()
            .expectStatus()
            .isCreated()
            .expectBody()
            .jsonPath("$.id")
            .doesNotExist()
            .jsonPath("$.teamId")
            .doesNotExist()
            .returnResult();
    Map<String, Object> invitation =
        mapper.readValue(invitationResult.getResponseBody(), Map.class);
    Assertions.assertEquals(Set.of("code", "expiresAt"), invitation.keySet());
    Assertions.assertEquals(
        "/api/teams/" + teamId + "/invitations/" + invitation.get("code"),
        invitationResult.getResponseHeaders().getFirst("Location"));

    EntityExchangeResult<Void> membershipResult =
        fixture
            .client()
            .post()
            .uri("/team-memberships")
            .header("Authorization", "Bearer " + bobToken)
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue("{\"code\":\"" + invitation.get("code") + "\"}")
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

  /** T4：双用户建团队 → 邀请加入 → 创建者移除成员 → 被移除者旧 JWT 访问团队返回 403。 */
  @Test
  @SuppressWarnings("unchecked")
  void removedMemberOldJwtGetsForbidden() {
    Fixture fixture = createFixture();
    registerUser(fixture.client(), "a@b.com", "alice");
    registerUser(fixture.client(), "b@b.com", "bob");
    String aliceToken = String.valueOf(login(fixture, "a@b.com").get("accessToken"));
    String bobToken = String.valueOf(login(fixture, "b@b.com").get("accessToken"));
    String teamId = createTeam(fixture, aliceToken, "team-a");

    byte[] invitationBody =
        fixture
            .client()
            .post()
            .uri("/teams/" + teamId + "/invitations")
            .header("Authorization", "Bearer " + aliceToken)
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue("{}")
            .exchange()
            .expectStatus()
            .isCreated()
            .expectBody()
            .returnResult()
            .getResponseBody();
    String code = String.valueOf(mapper.readValue(invitationBody, Map.class).get("code"));

    fixture
        .client()
        .post()
        .uri("/team-memberships")
        .header("Authorization", "Bearer " + bobToken)
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"code\":\"" + code + "\"}")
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
        .isForbidden()
        .expectHeader()
        .contentType(MediaType.APPLICATION_JSON)
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("无权限访问该团队");
  }
}
