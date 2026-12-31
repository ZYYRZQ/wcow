package com.wcow.platform.feature.auth;

import com.wcow.platform.feature.health.HealthController;
import com.wcow.platform.web.PlatformExceptionHandler;
import com.wcow.platform.web.TraceContextWebFilter;
import java.util.Map;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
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
 * <p>覆盖白名单放行、受保护路径缺失令牌返回 401 ProblemDto（含 traceId）与 /mcp/** 健康检查免令牌校验。
 */
class AuthWebFilterTest {

  /** 测试用 access 密钥。 */
  private static final String ACCESS_SECRET = "0123456789abcdef0123456789abcdef-access";

  /** 测试用 refresh 密钥。 */
  private static final String REFRESH_SECRET = "abcdef0123456789abcdef0123456789-refresh";

  /** 用于解析错误响应体的 ObjectMapper。 */
  private final JsonMapper mapper = JsonMapper.builder().build();

  /**
   * 构建挂载追踪、鉴权过滤器与测试控制器的测试客户端。
   *
   * @return WebTestClient 实例
   */
  @SuppressWarnings("unchecked")
  private WebTestClient client() {
    JwtProperties properties = new JwtProperties();
    properties.getAccess().setSecret(ACCESS_SECRET);
    properties.getAccess().setTtl(3600);
    properties.getRefresh().setSecret(REFRESH_SECRET);
    properties.getRefresh().setTtl(604800);
    JwtUtil jwtUtil = new JwtUtil(properties, mapper);
    StringRedisTemplate redisTemplate = Mockito.mock(StringRedisTemplate.class);
    ValueOperations<String, String> valueOperations = Mockito.mock(ValueOperations.class);
    Mockito.when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    SessionService sessionService = new SessionService(jwtUtil, properties, redisTemplate);
    AuthWebFilter filter = new AuthWebFilter(sessionService, jwtUtil, properties, mapper);
    return WebTestClient.bindToController(
            new HealthController(), new ProtectedController(), new McpController())
        .controllerAdvice(new PlatformExceptionHandler())
        .webFilter(new TraceContextWebFilter())
        .webFilter(filter)
        .build();
  }

  /** A1：白名单路径不带令牌直接放行。 */
  @Test
  void whitelistedPathWithoutTokenPasses() {
    client()
        .post()
        .uri("/api/v1/users")
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody(String.class)
        .isEqualTo("users-ok");
  }

  /** A2/T11：受保护路径无 Authorization 返回 401 问题详情且包含 traceId。 */
  @Test
  void protectedPathWithoutTokenReturnsUnauthenticated() {
    EntityExchangeResult<byte[]> result =
        client()
            .get()
            .uri("/api/v1/teams")
            .exchange()
            .expectStatus()
            .isUnauthorized()
            .expectHeader()
            .contentType(MediaType.APPLICATION_PROBLEM_JSON)
            .expectBody()
            .returnResult();
    String traceId = result.getResponseHeaders().getFirst("X-Trace-Id");
    Assertions.assertNotNull(traceId);
    Map<?, ?> body = mapper.readValue(result.getResponseBody(), Map.class);
    Assertions.assertEquals("UNAUTHENTICATED", body.get("code"));
    Assertions.assertEquals("https://wcow.local/errors/unauthenticated", body.get("type"));
    Assertions.assertEquals("UNAUTHENTICATED", body.get("title"));
    Assertions.assertEquals(401, body.get("status"));
    Assertions.assertEquals("未登录", body.get("detail"));
    Assertions.assertEquals("/api/v1/teams", body.get("instance"));
    Assertions.assertEquals(traceId, body.get("traceId"));
    Assertions.assertEquals(false, body.get("retryable"));
  }

  /** A3：/mcp/** 与健康检查路径不做令牌校验。 */
  @Test
  void mcpAndHealthSkipTokenValidation() {
    WebTestClient client = client();
    client
        .get()
        .uri("/api/v1/health")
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
    @GetMapping("/api/v1/teams")
    String teams() {
      return "teams-ok";
    }

    /**
     * 模拟注册免登录端点。
     *
     * @return 固定文本
     */
    @PostMapping("/api/v1/users")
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
