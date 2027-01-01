package com.wcow.platform.web;

import com.wcow.platform.feature.team.dto.TeamDto;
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
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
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

  /**
   * 构建模拟 Redis 存储与过滤器测试客户端。
   *
   * @param controller 测试控制器
   * @param valueOperations Redis 字符串操作 mock
   * @return WebTestClient 实例
   */
  @SuppressWarnings("unchecked")
  private WebTestClient client(Object controller, ValueOperations<String, String> valueOperations) {
    StringRedisTemplate redisTemplate = Mockito.mock(StringRedisTemplate.class);
    Mockito.when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    return WebTestClient.bindToController(controller)
        .webFilter(new IdempotencyWebFilter(redisTemplate, mapper))
        .build();
  }

  /**
   * 配置 ValueOperations mock 使用内存 Map 模拟 Redis 读写。
   *
   * @param store 内存存储
   * @return ValueOperations mock
   */
  @SuppressWarnings("unchecked")
  private ValueOperations<String, String> mockValueOperations(Map<String, String> store) {
    ValueOperations<String, String> valueOperations = Mockito.mock(ValueOperations.class);
    Mockito.when(valueOperations.get(Mockito.anyString()))
        .thenAnswer(invocation -> store.get(invocation.getArgument(0)));
    Mockito.doAnswer(
            invocation -> {
              store.put(invocation.getArgument(0), invocation.getArgument(1));
              return null;
            })
        .when(valueOperations)
        .set(Mockito.anyString(), Mockito.anyString(), Mockito.any(Duration.class));
    return valueOperations;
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
    ValueOperations<String, String> valueOperations = mockValueOperations(store);
    TestController controller = new TestController();
    WebTestClient client = client(controller, valueOperations);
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
    ValueOperations<String, String> valueOperations = mockValueOperations(store);
    TestController controller = new TestController();
    WebTestClient client = client(controller, valueOperations);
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
    ValueOperations<String, String> valueOperations = mockValueOperations(store);
    TestController controller = new TestController();
    WebTestClient client = client(controller, valueOperations);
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
    ValueOperations<String, String> valueOperations = mockValueOperations(store);
    TestController controller = new TestController();
    WebTestClient client = client(controller, valueOperations);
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
    Mockito.verifyNoInteractions(valueOperations);
    Assertions.assertEquals(0, controller.counter.get());
  }

  /** T23：首次返回 201 空响应体时，重放保留 Location 与重放标记头且响应体为空。 */
  @Test
  void duplicatePostReplaysEmptyBodyResponse() {
    Map<String, String> store = new ConcurrentHashMap<>();
    ValueOperations<String, String> valueOperations = mockValueOperations(store);
    EmptyBodyController controller = new EmptyBodyController();
    WebTestClient client = client(controller, valueOperations);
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
