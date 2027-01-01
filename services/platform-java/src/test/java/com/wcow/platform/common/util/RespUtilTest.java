package com.wcow.platform.common.util;

import com.wcow.platform.common.error.ErrorMessageDto;
import java.net.URI;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import reactor.core.publisher.Mono;

/**
 * {@link RespUtil} 的单元测试。
 *
 * <p>覆盖阻塞调用包装在 boundedElastic 线程执行，以及 200、201、201 带响应体、204 与错误响应的组装结果。
 */
class RespUtilTest {

  /** T1：call 在 boundedElastic 线程执行并返回结果。 */
  @Test
  void callRunsOnBoundedElastic() {
    String threadName = RespUtil.call(() -> Thread.currentThread().getName()).block();
    Assertions.assertNotNull(threadName);
    Assertions.assertTrue(threadName.startsWith("boundedElastic"), threadName);
  }

  /** T2：run 执行阻塞调用并发出完成信号。 */
  @Test
  void runExecutesRunnable() {
    AtomicInteger counter = new AtomicInteger();
    RespUtil.run(counter::incrementAndGet).block();
    Assertions.assertEquals(1, counter.get());
  }

  /** T3：ok 组装 200 与响应体。 */
  @Test
  void okReturnsBody() {
    ResponseEntity<String> response = RespUtil.ok(Mono.just("v")).block();
    Assertions.assertNotNull(response);
    Assertions.assertEquals(200, response.getStatusCode().value());
    Assertions.assertEquals("v", response.getBody());
  }

  /** T4：created 组装 201 与 Location 响应头且无响应体。 */
  @Test
  void createdReturnsLocationWithoutBody() {
    ResponseEntity<Void> response =
        RespUtil.created(Mono.just(1), value -> URI.create("/api/x/" + value)).block();
    Assertions.assertNotNull(response);
    Assertions.assertEquals(201, response.getStatusCode().value());
    Assertions.assertEquals(URI.create("/api/x/1"), response.getHeaders().getLocation());
    Assertions.assertNull(response.getBody());
  }

  /** T5：createdWithBody 组装 201、Location 响应头与响应体。 */
  @Test
  void createdWithBodyReturnsLocationAndBody() {
    ResponseEntity<String> response =
        RespUtil.createdWithBody(Mono.just("b"), value -> URI.create("/api/x/1")).block();
    Assertions.assertNotNull(response);
    Assertions.assertEquals(201, response.getStatusCode().value());
    Assertions.assertEquals(URI.create("/api/x/1"), response.getHeaders().getLocation());
    Assertions.assertEquals("b", response.getBody());
  }

  /** T6：noContent 组装 204 且无响应体。 */
  @Test
  void noContentReturnsNoBody() {
    ResponseEntity<Void> response = RespUtil.noContent(Mono.empty()).block();
    Assertions.assertNotNull(response);
    Assertions.assertEquals(204, response.getStatusCode().value());
    Assertions.assertNull(response.getBody());
  }

  /** T7：fail 组装指定状态码、application/json 与仅含 message 的响应体。 */
  @Test
  void failReturnsMessageOnly() {
    ResponseEntity<ErrorMessageDto> response = RespUtil.fail(HttpStatus.BAD_REQUEST, "参数非法");
    Assertions.assertEquals(400, response.getStatusCode().value());
    Assertions.assertEquals(MediaType.APPLICATION_JSON, response.getHeaders().getContentType());
    Assertions.assertNotNull(response.getBody());
    Assertions.assertEquals("参数非法", response.getBody().message());
  }
}
