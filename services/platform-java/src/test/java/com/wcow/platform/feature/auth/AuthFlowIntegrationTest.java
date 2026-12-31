package com.wcow.platform.feature.auth;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wcow.platform.feature.project.api.IProjectService;
import com.wcow.platform.feature.team.InviteService;
import com.wcow.platform.feature.team.TeamController;
import com.wcow.platform.feature.team.TeamEntity;
import com.wcow.platform.feature.team.TeamMapper;
import com.wcow.platform.feature.team.TeamMemberMapper;
import com.wcow.platform.feature.team.TeamService;
import com.wcow.platform.feature.user.UserController;
import com.wcow.platform.feature.user.UserEntity;
import com.wcow.platform.feature.user.UserMapper;
import com.wcow.platform.feature.user.UserService;
import com.wcow.platform.web.PlatformExceptionHandler;
import com.wcow.platform.web.TraceContextWebFilter;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * 注册、登录与鉴权链路集成测试。
 *
 * <p>使用 Map 模拟 Redis、内存仓储模拟数据库，验证注册 → 登录 → 携令牌访问团队列表的完整 WebFlux 链路， 以及登录密码错误返回 401。
 */
class AuthFlowIntegrationTest {

  /** 测试用 access 密钥。 */
  private static final String ACCESS_SECRET = "0123456789abcdef0123456789abcdef-access";

  /** 测试用 refresh 密钥。 */
  private static final String REFRESH_SECRET = "abcdef0123456789abcdef0123456789-refresh";

  /** 用于解析登录响应与断言结果。 */
  private final JsonMapper mapper = JsonMapper.builder().build();

  /**
   * 测试夹具，持有测试客户端与内存 Redis 存储。
   *
   * @param client WebTestClient 实例
   * @param redisStore 内存 Redis 存储
   */
  private record Fixture(WebTestClient client, Map<String, String> redisStore) {}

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

    Map<String, String> redisStore = new ConcurrentHashMap<>();
    StringRedisTemplate redisTemplate = Mockito.mock(StringRedisTemplate.class);
    ValueOperations<String, String> valueOperations = Mockito.mock(ValueOperations.class);
    Mockito.when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    Mockito.when(valueOperations.get(Mockito.anyString()))
        .thenAnswer(invocation -> redisStore.get(invocation.getArgument(0)));
    Mockito.doAnswer(
            invocation -> {
              redisStore.put(invocation.getArgument(0), invocation.getArgument(1));
              return null;
            })
        .when(valueOperations)
        .set(Mockito.anyString(), Mockito.anyString(), Mockito.any(Duration.class));

    UserMapper userMapper = Mockito.mock(UserMapper.class);
    AtomicReference<UserEntity> storedUser = new AtomicReference<>();
    Mockito.when(userMapper.insert(Mockito.any(UserEntity.class)))
        .thenAnswer(invocation -> {
          UserEntity entity = invocation.getArgument(0);
          entity.setId(1L);
          storedUser.set(entity);
          return 1;
        });
    Mockito.when(userMapper.selectOne(Mockito.any())).thenAnswer(invocation -> storedUser.get());

    TeamMapper teamMapper = Mockito.mock(TeamMapper.class);
    TeamMemberMapper teamMemberMapper = Mockito.mock(TeamMemberMapper.class);
    IProjectService projectService = Mockito.mock(IProjectService.class);
    Mockito.doReturn(new Page<TeamEntity>(1, 10))
        .when(teamMapper)
        .selectPage(Mockito.any(), Mockito.any());

    UserService userService = new UserService(userMapper);
    SessionService sessionService = new SessionService(jwtUtil, properties, redisTemplate);
    TeamService teamService =
        new TeamService(teamMapper, teamMemberMapper, projectService, redisTemplate);
    InviteService inviteService = Mockito.mock(InviteService.class);
    AuthWebFilter authWebFilter = new AuthWebFilter(sessionService, jwtUtil, properties, mapper);
    WebTestClient client =
        WebTestClient.bindToController(
                new UserController(userService),
                new SessionController(properties, sessionService, userService),
                new TeamController(teamService, inviteService))
            .controllerAdvice(new PlatformExceptionHandler())
            .webFilter(new TraceContextWebFilter())
            .webFilter(authWebFilter)
            .build();
    return new Fixture(client, redisStore);
  }

  /**
   * 注册测试用户。
   *
   * @param client WebTestClient 实例
   */
  private void register(WebTestClient client) {
    client
        .post()
        .uri("/api/v1/users")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"email\":\"a@b.com\",\"password\":\"password1\",\"displayName\":\"alice\"}")
        .exchange()
        .expectStatus()
        .isCreated()
        .expectBody()
        .jsonPath("$.id")
        .isEqualTo("1");
  }

  /** R3：注册 → 登录 → 携令牌 GET 团队列表返回 200 空列表。 */
  @Test
  @SuppressWarnings("unchecked")
  void registerLoginAndListTeams() {
    Fixture fixture = createFixture();
    register(fixture.client());
    EntityExchangeResult<byte[]> loginResult =
        fixture
            .client()
            .post()
            .uri("/api/v1/sessions")
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue("{\"email\":\"a@b.com\",\"password\":\"password1\"}")
            .exchange()
            .expectStatus()
            .isCreated()
            .expectBody()
            .returnResult();
    Map<String, Object> loginBody = mapper.readValue(loginResult.getResponseBody(), Map.class);
    Assertions.assertNotNull(loginBody.get("accessToken"));
    Assertions.assertNotNull(loginBody.get("refreshToken"));
    String accessToken = String.valueOf(loginBody.get("accessToken"));
    fixture
        .client()
        .get()
        .uri("/api/v1/teams")
        .header("Authorization", "Bearer " + accessToken)
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.total")
        .isEqualTo("0")
        .jsonPath("$.list")
        .isEmpty();
  }

  /** T15：免鉴权 PATCH /api/v1/sessions/current（merge-patch）返回 200 新令牌对。 */
  @Test
  @SuppressWarnings("unchecked")
  void refreshSessionWithoutAuthorizationReturnsNewTokens() {
    Fixture fixture = createFixture();
    register(fixture.client());
    EntityExchangeResult<byte[]> loginResult =
        fixture
            .client()
            .post()
            .uri("/api/v1/sessions")
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue("{\"email\":\"a@b.com\",\"password\":\"password1\"}")
            .exchange()
            .expectStatus()
            .isCreated()
            .expectBody()
            .returnResult();
    Map<String, Object> loginBody = mapper.readValue(loginResult.getResponseBody(), Map.class);
    String refreshToken = String.valueOf(loginBody.get("refreshToken"));
    fixture
        .client()
        .patch()
        .uri("/api/v1/sessions/current")
        .contentType(MediaType.valueOf("application/merge-patch+json"))
        .bodyValue("{\"refreshToken\":\"" + refreshToken + "\"}")
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.accessToken")
        .isNotEmpty()
        .jsonPath("$.refreshToken")
        .isNotEmpty();
  }

  /** R4：登录密码错误返回 401。 */
  @Test
  void loginWithWrongPasswordReturnsUnauthenticated() {
    Fixture fixture = createFixture();
    register(fixture.client());
    fixture
        .client()
        .post()
        .uri("/api/v1/sessions")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"email\":\"a@b.com\",\"password\":\"wrongpass1\"}")
        .exchange()
        .expectStatus()
        .isUnauthorized()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("UNAUTHENTICATED");
  }
}
