package com.wcow.platform.feature.auth;

import com.wcow.platform.common.util.RedisUtil;
import com.wcow.platform.feature.health.HealthController;
import com.wcow.platform.support.LogCapture;
import com.wcow.platform.web.PlatformExceptionHandler;
import com.wcow.platform.web.TraceContextWebFilter;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link AuthWebFilter} 的单元测试。
 *
 * <p>覆盖白名单放行、受保护路径缺失令牌或非法令牌返回 401 未登录、登录过期返回 403 登录过期、Redis 异常返回 500 服务内部错误、traceId 经 X-Trace-Id
 * 响应头回写与 /mcp/** 健康检查免令牌校验。
 */
class AuthWebFilterTest {

  /** 测试用 access 密钥。 */
  private static final String ACCESS_SECRET = "0123456789abcdef0123456789abcdef-access";

  /** 测试用 refresh 密钥。 */
  private static final String REFRESH_SECRET = "abcdef0123456789abcdef0123456789-refresh";

  /** 用于解析错误响应体的 ObjectMapper。 */
  private final JsonMapper mapper = JsonMapper.builder().build();

  /**
   * 构建测试用 JWT 配置。
   *
   * @return JWT 配置
   */
  private JwtProperties properties() {
    JwtProperties properties = new JwtProperties();
    properties.getAccess().setSecret(ACCESS_SECRET);
    properties.getAccess().setTtl(3600);
    properties.getRefresh().setSecret(REFRESH_SECRET);
    properties.getRefresh().setTtl(604800);
    return properties;
  }

  /**
   * 构建挂载追踪、鉴权过滤器与测试控制器的测试客户端。
   *
   * @return WebTestClient 实例
   */
  private WebTestClient client() {
    return client(Mockito.mock(RedisUtil.class));
  }

  /**
   * 使用指定 Redis 工具构建测试客户端。
   *
   * @param redisUtil Redis 工具 mock
   * @return WebTestClient 实例
   */
  private WebTestClient client(RedisUtil redisUtil) {
    JwtProperties properties = properties();
    JwtUtil jwtUtil = new JwtUtil(properties);
    SessionService sessionService = new SessionService(jwtUtil, properties, redisUtil);
    AuthWebFilter filter = new AuthWebFilter(sessionService, jwtUtil, properties, mapper);
    return WebTestClient.bindToController(
            new HealthController(), new ProtectedController(), new McpController())
        .controllerAdvice(new PlatformExceptionHandler())
        .webFilter(new TraceContextWebFilter())
        .webFilter(filter)
        .build();
  }

  /**
   * 构造指定版本与过期偏移的 access 令牌。
   *
   * @param version 会话版本号
   * @param expOffset 过期时间相对当前时间的秒偏移
   * @return access 令牌
   */
  private String accessToken(long version, long expOffset) {
    JwtProperties properties = properties();
    JwtUtil jwtUtil = new JwtUtil(properties);
    long now = Instant.now().getEpochSecond();
    return jwtUtil.encode(new JwtUtil.Payload("7", now, now + expOffset, version), ACCESS_SECRET);
  }

  /** A1：白名单路径不带令牌直接放行。 */
  @Test
  void whitelistedPathWithoutTokenPasses() {
    client()
        .post()
        .uri("/users")
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody(String.class)
        .isEqualTo("users-ok");
  }

  /** T20：受保护路径无 Authorization 返回 401 且仅返回 message 字段。 */
  @Test
  void protectedPathWithoutTokenReturnsUnauthenticated() {
    EntityExchangeResult<byte[]> result =
        client()
            .get()
            .uri("/teams")
            .exchange()
            .expectStatus()
            .isUnauthorized()
            .expectHeader()
            .contentType(MediaType.APPLICATION_JSON)
            .expectBody()
            .returnResult();
    String traceId = result.getResponseHeaders().getFirst("X-Trace-Id");
    Assertions.assertNotNull(traceId);
    Map<?, ?> body = mapper.readValue(result.getResponseBody(), Map.class);
    Assertions.assertEquals("未登录", body.get("message"));
    Assertions.assertEquals(Set.of("message"), body.keySet());
  }

  /** T7：空白 Authorization 请求头返回 401 未登录。 */
  @Test
  void blankAuthorizationReturnsUnauthenticated() {
    client()
        .get()
        .uri("/teams")
        .header("Authorization", "   ")
        .exchange()
        .expectStatus()
        .isUnauthorized()
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("未登录");
  }

  /** T8：携带非法令牌返回 401 未登录。 */
  @Test
  void malformedBearerTokenReturnsUnauthenticated() {
    client()
        .get()
        .uri("/teams")
        .header("Authorization", "Bearer malformed-token")
        .exchange()
        .expectStatus()
        .isUnauthorized()
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("未登录");
  }

  /** T9：签名合法但会话版本失效或 JWT 过期的令牌返回 403 登录过期。 */
  @Test
  void expiredOrRevokedTokenReturnsLoginExpired() {
    RedisUtil redisUtil = Mockito.mock(RedisUtil.class);
    Mockito.when(redisUtil.get("wcow:session:7")).thenReturn("1");
    client(redisUtil)
        .get()
        .uri("/teams")
        .header("Authorization", "Bearer " + accessToken(99, 3600))
        .exchange()
        .expectStatus()
        .isEqualTo(403)
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("登录过期");

    client(Mockito.mock(RedisUtil.class))
        .get()
        .uri("/teams")
        .header("Authorization", "Bearer " + accessToken(1, -10))
        .exchange()
        .expectStatus()
        .isEqualTo(403)
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("登录过期");
  }

  /** T10：鉴权阶段 Redis 读取异常返回 500 服务内部错误并记录 ERROR 日志。 */
  @Test
  void redisFailureDuringAuthReturnsInternal() throws Exception {
    RedisUtil redisUtil = Mockito.mock(RedisUtil.class);
    Mockito.when(redisUtil.get("wcow:session:7")).thenThrow(new RuntimeException("redis down"));
    try (LogCapture capture = new LogCapture()) {
      client(redisUtil)
          .get()
          .uri("/teams")
          .header("Authorization", "Bearer " + accessToken(1, 3600))
          .exchange()
          .expectStatus()
          .isEqualTo(500)
          .expectHeader()
          .contentType(MediaType.APPLICATION_JSON)
          .expectBody()
          .jsonPath("$.message")
          .isEqualTo("服务内部错误");
      boolean hasError = false;
      for (String line : capture.lines()) {
        Map<?, ?> parsed = mapper.readValue(line.strip(), Map.class);
        if ("ERROR".equals(parsed.get("level"))) {
          hasError = true;
        }
      }
      Assertions.assertTrue(hasError);
    }
  }

  /** A3：/mcp/** 与健康检查路径不做令牌校验。 */
  @Test
  void mcpAndHealthSkipTokenValidation() {
    WebTestClient client = client();
    client
        .get()
        .uri("/health")
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("ok");
    client
        .post()
        .uri("/mcp/mcp-code")
        .header("Authorization", "Bearer malformed-token")
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody(String.class)
        .isEqualTo("mcp-ok");
    Assertions.assertEquals(HttpStatus.OK.value(), 200);
  }

  /** 受保护控制器，用于验证鉴权拦截。 */
  @RestController
  static class ProtectedController {

    /**
     * 返回受保护资源内容。
     *
     * @return 固定文本
     */
    @GetMapping("/teams")
    String teams() {
      return "teams-ok";
    }

    /**
     * 模拟注册免登录端点。
     *
     * @return 固定文本
     */
    @PostMapping("/users")
    String users() {
      return "users-ok";
    }
  }

  /** MCP 路径测试控制器。 */
  @RestController
  @RequestMapping("/mcp")
  static class McpController {

    /**
     * 模拟 MCP 协议端点。
     *
     * @return 固定文本
     */
    @PostMapping("/{service}")
    String handle() {
      return "mcp-ok";
    }
  }
}
