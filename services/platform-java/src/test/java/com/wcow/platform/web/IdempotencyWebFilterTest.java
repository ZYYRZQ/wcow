package com.wcow.platform.web;

import com.wcow.platform.common.serialization.JsonSerializer;
import com.wcow.platform.common.util.RedisUtil;
import com.wcow.platform.feature.team.dto.TeamDto;
import com.wcow.platform.support.LogCapture;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link IdempotencyWebFilter} 的单元测试。
 *
 * <p>覆盖同 Idempotency-Key 重复 POST 返回首次状态码、Location 与响应体，重放响应带 {@code Idempotency-Replayed: true}
 * 头，同键不同请求体返回 422，以及非法 key 返回 400。
 */
class IdempotencyWebFilterTest {

  /** 用于构造过滤器与解析响应体的 ObjectMapper。 */
  private final JsonMapper mapper = JsonMapper.builder().build();

  /** 被测过滤器使用的 JSON 序列化器。 */
  private final JsonSerializer jsonSerializer = JsonSerializer.create(mapper);

  /**
   * 构建模拟 Redis 存储与过滤器测试客户端。
   *
   * @param controller 测试控制器
   * @param redisUtil Redis 工具 mock
   * @return WebTestClient 实例
   */
  private WebTestClient client(Object controller, RedisUtil redisUtil) {
    return WebTestClient.bindToController(controller)
        .webFilter(new IdempotencyWebFilter(redisUtil, jsonSerializer))
        .build();
  }

  /**
   * 配置 RedisUtil mock 使用内存 Map 模拟 Redis 读写。
   *
   * @param store 内存存储
   * @return RedisUtil mock
   */
  private RedisUtil mockRedisUtil(Map<String, String> store) {
    RedisUtil redisUtil = Mockito.mock(RedisUtil.class);
    Mockito.when(redisUtil.get(Mockito.anyString()))
        .thenAnswer(invocation -> store.get(invocation.getArgument(0)));
    Mockito.doAnswer(
            invocation -> {
              store.put(invocation.getArgument(0), invocation.getArgument(1));
              return null;
            })
        .when(redisUtil)
        .set(Mockito.anyString(), Mockito.anyString(), Mockito.any(Duration.class));
    return redisUtil;
  }

  /**
   * 计算请求体的 SHA-256 十六进制哈希。
   *
   * @param text 请求体文本
   * @return 64 位小写十六进制哈希
   * @throws Exception JDK 缺少 SHA-256 算法
   */
  private static String sha256(String text) throws Exception {
    MessageDigest digest = MessageDigest.getInstance("SHA-256");
    return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
  }

  /** D1/T4：同 Idempotency-Key 且请求体一致的重复 POST 返回首次响应并标记重放。 */
  @Test
  void duplicatePostReplaysFirstResponse() {
    Map<String, String> store = new ConcurrentHashMap<>();
    RedisUtil redisUtil = mockRedisUtil(store);
    TestController controller = new TestController();
    WebTestClient client = client(controller, redisUtil);
    client
        .post()
        .uri("/teams")
        .header("Idempotency-Key", "key-1")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"name\":\"team\"}")
        .exchange()
        .expectStatus()
        .isCreated()
        .expectHeader()
        .doesNotExist("Idempotency-Replayed")
        .expectHeader()
        .valueEquals("Location", "/api/teams/1")
        .expectBody()
        .jsonPath("$.id")
        .isEqualTo("1");
    client
        .post()
        .uri("/teams")
        .header("Idempotency-Key", "key-1")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"name\":\"team\"}")
        .exchange()
        .expectStatus()
        .isCreated()
        .expectHeader()
        .valueEquals("Idempotency-Replayed", "true")
        .expectHeader()
        .valueEquals("Location", "/api/teams/1")
        .expectBody()
        .jsonPath("$.name")
        .isEqualTo("team");
    Assertions.assertEquals(1, controller.counter.get());
    Assertions.assertTrue(store.containsKey("wcow:idem:key-1"));
  }

  /** T3：同 Idempotency-Key 不同请求体返回 422 IDEMPOTENCY_CONFLICT 问题详情。 */
  @Test
  void sameKeyDifferentBodyReturnsConflict() {
    Map<String, String> store = new ConcurrentHashMap<>();
    RedisUtil redisUtil = mockRedisUtil(store);
    TestController controller = new TestController();
    WebTestClient client = client(controller, redisUtil);
    client
        .post()
        .uri("/teams")
        .header("Idempotency-Key", "key-conflict")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"name\":\"team\"}")
        .exchange()
        .expectStatus()
        .isCreated();
    client
        .post()
        .uri("/teams")
        .header("Idempotency-Key", "key-conflict")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"name\":\"other\"}")
        .exchange()
        .expectStatus()
        .isEqualTo(422)
        .expectHeader()
        .contentType(MediaType.APPLICATION_JSON)
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("幂等键已用于不同请求体");
    Assertions.assertEquals(1, controller.counter.get());
  }

  /** T5：首次携带合法幂等键请求无重放头，缓存记录请求体 SHA-256 哈希。 */
  @Test
  void firstRequestCachesRequestBodyHash() throws Exception {
    Map<String, String> store = new ConcurrentHashMap<>();
    RedisUtil redisUtil = mockRedisUtil(store);
    TestController controller = new TestController();
    WebTestClient client = client(controller, redisUtil);
    client
        .post()
        .uri("/teams")
        .header("Idempotency-Key", "key-hash")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"name\":\"team\"}")
        .exchange()
        .expectStatus()
        .isCreated()
        .expectHeader()
        .doesNotExist("Idempotency-Replayed");
    String cached = store.get("wcow:idem:key-hash");
    Assertions.assertNotNull(cached);
    Map<?, ?> cache = mapper.readValue(cached, Map.class);
    Assertions.assertEquals(sha256("{\"name\":\"team\"}"), cache.get("requestHash"));
    Assertions.assertEquals(1, controller.counter.get());
  }

  /** D2：Idempotency-Key 含非法字符返回 400 问题详情。 */
  @Test
  void invalidIdempotencyKeyReturnsBadRequest() {
    Map<String, String> store = new ConcurrentHashMap<>();
    RedisUtil redisUtil = mockRedisUtil(store);
    TestController controller = new TestController();
    WebTestClient client = client(controller, redisUtil);
    client
        .post()
        .uri("/teams")
        .header("Idempotency-Key", "bad key!")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{}")
        .exchange()
        .expectStatus()
        .isBadRequest()
        .expectHeader()
        .contentType(MediaType.APPLICATION_JSON)
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("Idempotency-Key 非法");
    Mockito.verifyNoInteractions(redisUtil);
    Assertions.assertEquals(0, controller.counter.get());
  }

  /** T23：首次返回 201 空响应体时，重放保留 Location 与重放标记头且响应体为空。 */
  @Test
  void duplicatePostReplaysEmptyBodyResponse() {
    Map<String, String> store = new ConcurrentHashMap<>();
    RedisUtil redisUtil = mockRedisUtil(store);
    EmptyBodyController controller = new EmptyBodyController();
    WebTestClient client = client(controller, redisUtil);
    client
        .post()
        .uri("/empty-teams")
        .header("Idempotency-Key", "key-empty")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"name\":\"team\"}")
        .exchange()
        .expectStatus()
        .isCreated()
        .expectHeader()
        .doesNotExist("Idempotency-Replayed")
        .expectHeader()
        .valueEquals("Location", "/api/teams/2")
        .expectBody()
        .isEmpty();
    client
        .post()
        .uri("/empty-teams")
        .header("Idempotency-Key", "key-empty")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"name\":\"team\"}")
        .exchange()
        .expectStatus()
        .isCreated()
        .expectHeader()
        .valueEquals("Idempotency-Replayed", "true")
        .expectHeader()
        .valueEquals("Location", "/api/teams/2")
        .expectBody()
        .isEmpty();
    Assertions.assertEquals(1, controller.counter.get());
  }

  /** U18：读取 Redis 抛出运行时异常时返回 500 并记录 ERROR 日志。 */
  @Test
  void redisReadFailureReturnsInternalAndLogsError() throws Exception {
    RedisUtil redisUtil = Mockito.mock(RedisUtil.class);
    Mockito.when(redisUtil.get(Mockito.anyString())).thenThrow(new RuntimeException("redis down"));
    TestController controller = new TestController();
    WebTestClient client = client(controller, redisUtil);
    try (LogCapture capture = new LogCapture()) {
      client
          .post()
          .uri("/teams")
          .header("Idempotency-Key", "key-error")
          .contentType(MediaType.APPLICATION_JSON)
          .bodyValue("{\"name\":\"team\"}")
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
        if ("ERROR".equals(parsed.get("level")) && "读取幂等缓存失败".equals(parsed.get("message"))) {
          hasError = true;
        }
      }
      Assertions.assertTrue(hasError);
      Assertions.assertEquals(0, controller.counter.get());
    }
  }

  /** T17：首次响应为 401 或 403 时不写幂等缓存，后续同键请求重新执行。 */
  @Test
  void authFailureResponsesAreNotCached() {
    Map<String, String> store = new ConcurrentHashMap<>();
    RedisUtil redisUtil = mockRedisUtil(store);
    AuthFailureController controller = new AuthFailureController();
    WebTestClient client = client(controller, redisUtil);
    for (int status : new int[] {401, 403}) {
      String key = "key-auth-" + status;
      String body = "{\"status\":" + status + "}";
      client
          .post()
          .uri("/auth-failure")
          .header("Idempotency-Key", key)
          .contentType(MediaType.APPLICATION_JSON)
          .bodyValue(body)
          .exchange()
          .expectStatus()
          .isEqualTo(status)
          .expectHeader()
          .doesNotExist("Idempotency-Replayed");
      Assertions.assertFalse(store.containsKey("wcow:idem:" + key));
      client
          .post()
          .uri("/auth-failure")
          .header("Idempotency-Key", key)
          .contentType(MediaType.APPLICATION_JSON)
          .bodyValue(body)
          .exchange()
          .expectStatus()
          .isEqualTo(status)
          .expectHeader()
          .doesNotExist("Idempotency-Replayed");
      Assertions.assertFalse(store.containsKey("wcow:idem:" + key));
    }
    Assertions.assertEquals(4, controller.counter.get());
  }

  /** 鉴权失败测试控制器，根据请求体返回 401 或 403。 */
  @RestController
  static class AuthFailureController {

    /** 控制器调用次数，用于验证 401/403 响应未被重放。 */
    private final AtomicInteger counter = new AtomicInteger();

    /**
     * 返回指定鉴权失败状态码。
     *
     * @param body 包含 status 的 JSON 请求体
     * @return 401 或 403 响应
     */
    @PostMapping("/auth-failure")
    ResponseEntity<String> fail(@RequestBody String body) {
      counter.incrementAndGet();
      int status = body.contains("401") ? 401 : 403;
      return ResponseEntity.status(status)
          .contentType(MediaType.APPLICATION_JSON)
          .body("{\"message\":\"" + (status == 401 ? "未登录" : "登录过期") + "\"}");
    }
  }

  /** 测试控制器，记录被调用次数并返回固定团队创建响应。 */
  @RestController
  static class TestController {

    /** 控制器调用次数，用于验证重放不再进入控制器。 */
    private final AtomicInteger counter = new AtomicInteger();

    /**
     * 创建团队测试端点。
     *
     * @param body 请求体
     * @return 201 与固定团队载体
     */
    @PostMapping("/teams")
    ResponseEntity<TeamDto> create(@RequestBody String body) {
      counter.incrementAndGet();
      return ResponseEntity.created(URI.create("/api/teams/1"))
          .body(new TeamDto("1", "team", "2026-12-31T00:00:00Z"));
    }
  }

  /** 空响应体测试控制器，用于验证首次结果无响应体时的幂等重放。 */
  @RestController
  static class EmptyBodyController {

    /** 控制器调用次数，用于验证重放不再进入控制器。 */
    private final AtomicInteger counter = new AtomicInteger();

    /**
     * 创建团队并返回空响应体。
     *
     * @param body 请求体
     * @return 201 与 Location 响应头，无响应体
     */
    @PostMapping("/empty-teams")
    ResponseEntity<Void> create(@RequestBody String body) {
      counter.incrementAndGet();
      return ResponseEntity.created(URI.create("/api/teams/2")).build();
    }
  }
}
