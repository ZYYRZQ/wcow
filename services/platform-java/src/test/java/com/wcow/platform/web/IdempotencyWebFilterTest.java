package com.wcow.platform.web;

import com.wcow.platform.feature.team.dto.TeamDto;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link IdempotencyWebFilter} 的单元测试。
 *
 * <p>覆盖同 Idempotency-Key 重复 POST 返回首次状态码、Location 与响应体，以及非法 key 返回 400。
 */
class IdempotencyWebFilterTest {

  /** 用于构造过滤器与解析响应体的 ObjectMapper。 */
  private final JsonMapper mapper = JsonMapper.builder().build();

  /**
   * 构建模拟 Redis 存储与过滤器测试客户端。
   *
   * @param controller 测试控制器
   * @param store 模拟 Redis 存储
   * @param valueOperations Redis 字符串操作 mock
   * @return WebTestClient 实例
   */
  @SuppressWarnings("unchecked")
  private WebTestClient client(
      TestController controller,
      Map<String, String> store,
      ValueOperations<String, String> valueOperations) {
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

  /** D1：同 Idempotency-Key 重复 POST 创建团队返回首次响应体与 Location。 */
  @Test
  void duplicatePostReplaysFirstResponse() {
    Map<String, String> store = new ConcurrentHashMap<>();
    ValueOperations<String, String> valueOperations = mockValueOperations(store);
    TestController controller = new TestController();
    WebTestClient client = client(controller, store, valueOperations);
    client
        .post()
        .uri("/api/v1/teams")
        .header("Idempotency-Key", "key-1")
        .exchange()
        .expectStatus()
        .isCreated()
        .expectHeader()
        .valueEquals("Location", "/api/v1/teams/1")
        .expectBody()
        .jsonPath("$.id")
        .isEqualTo("1");
    client
        .post()
        .uri("/api/v1/teams")
        .header("Idempotency-Key", "key-1")
        .exchange()
        .expectStatus()
        .isCreated()
        .expectHeader()
        .valueEquals("Location", "/api/v1/teams/1")
        .expectBody()
        .jsonPath("$.name")
        .isEqualTo("team");
    Assertions.assertEquals(1, controller.counter.get());
    Assertions.assertTrue(store.containsKey("wcow:idem:key-1"));
  }

  /** D2：Idempotency-Key 含非法字符返回 400。 */
  @Test
  void invalidIdempotencyKeyReturnsBadRequest() {
    Map<String, String> store = new ConcurrentHashMap<>();
    ValueOperations<String, String> valueOperations = mockValueOperations(store);
    TestController controller = new TestController();
    WebTestClient client = client(controller, store, valueOperations);
    client
        .post()
        .uri("/api/v1/teams")
        .header("Idempotency-Key", "bad key!")
        .exchange()
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("INVALID_ARGUMENT");
    Mockito.verifyNoInteractions(valueOperations);
    Assertions.assertEquals(0, controller.counter.get());
  }

  /** 测试控制器，记录被调用次数并返回固定团队创建响应。 */
  @RestController
  static class TestController {

    /** 控制器调用次数，用于验证重放不再进入控制器。 */
    private final AtomicInteger counter = new AtomicInteger();

    /**
     * 创建团队测试端点。
     *
     * @return 201 与固定团队载体
     */
    @PostMapping("/api/v1/teams")
    ResponseEntity<TeamDto> create() {
      counter.incrementAndGet();
      return ResponseEntity.created(URI.create("/api/v1/teams/1"))
          .body(new TeamDto("1", "team", "2026-12-31T00:00:00Z"));
    }
  }
}
