package com.wcow.platform.web;

import com.wcow.platform.common.trace.TraceConstant;
import com.wcow.platform.common.trace.TraceContextDto;
import com.wcow.platform.feature.health.HealthController;
import com.wcow.platform.support.LogCapture;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link TraceContextWebFilter} 的单元测试。
 *
 * <p>验证无头与合法头解析、非法步骤归一、访问日志级别映射，以及健康检查成功不输出访问日志。
 */
class TraceContextWebFilterTest {

  /** 用于解析日志 JSON 的 JsonMapper。 */
  private final JsonMapper mapper = JsonMapper.builder().build();

  /**
   * 构建挂载追踪过滤器与测试控制器的测试客户端。
   *
   * @return WebTestClient 实例
   */
  private WebTestClient webTestClient() {
    return WebTestClient.bindToController(
            new EchoController(), new HealthController(), new StatusController())
        .webFilter(new TraceContextWebFilter())
        .build();
  }

  /**
   * 验证无头请求生成 UUID 与 step=1，合法头请求复用原值并回写响应头。
   *
   * @throws Exception 解析日志 JSON 失败
   */
  @Test
  @SuppressWarnings("unchecked")
  void resolvesTraceFromHeaders() throws Exception {
    WebTestClient client = webTestClient();
    try (LogCapture capture = new LogCapture()) {
      org.springframework.test.web.reactive.server.EntityExchangeResult<String> first =
          client
              .get()
              .uri("/api/v1/echo")
              .exchange()
              .expectStatus()
              .isOk()
              .expectHeader()
              .valueMatches(TraceConstant.TRACE_ID_HEADER, "[0-9a-f]{32}")
              .expectHeader()
              .valueEquals(TraceConstant.TRACE_STEP_HEADER, "1")
              .expectBody(String.class)
              .returnResult();
      String generatedTraceId = first.getResponseHeaders().getFirst(TraceConstant.TRACE_ID_HEADER);
      Assertions.assertEquals(generatedTraceId + ":1", first.getResponseBody());
      client
          .get()
          .uri("/api/v1/echo")
          .header(TraceConstant.TRACE_ID_HEADER, "t-java-1")
          .header(TraceConstant.TRACE_STEP_HEADER, "3")
          .exchange()
          .expectStatus()
          .isOk()
          .expectHeader()
          .valueEquals(TraceConstant.TRACE_ID_HEADER, "t-java-1")
          .expectHeader()
          .valueEquals(TraceConstant.TRACE_STEP_HEADER, "3")
          .expectBody(String.class)
          .isEqualTo("t-java-1:3");

      List<Map<String, Object>> logs = accessLogs(capture.lines());
      Assertions.assertEquals(2, logs.size());
      Assertions.assertEquals(generatedTraceId, logs.get(0).get("traceId"));
      Assertions.assertEquals(1, logs.get(0).get("step"));
      Assertions.assertEquals("t-java-1", logs.get(1).get("traceId"));
      Assertions.assertEquals(3, logs.get(1).get("step"));
    }
  }

  /**
   * 验证非法步骤头归一为 step=1 且 traceId 复用，访问日志 step 同为 1。
   *
   * @throws Exception 解析日志 JSON 失败
   */
  @Test
  void invalidStepHeadersFallBackToOne() throws Exception {
    WebTestClient client = webTestClient();
    try (LogCapture capture = new LogCapture()) {
      for (String step : List.of("x", "0", "-2", "99999999999999999999")) {
        client
            .get()
            .uri("/api/v1/echo")
            .header(TraceConstant.TRACE_ID_HEADER, "t-java-9")
            .header(TraceConstant.TRACE_STEP_HEADER, step)
            .exchange()
            .expectStatus()
            .isOk()
            .expectHeader()
            .valueEquals(TraceConstant.TRACE_ID_HEADER, "t-java-9")
            .expectHeader()
            .valueEquals(TraceConstant.TRACE_STEP_HEADER, "1")
            .expectBody(String.class)
            .isEqualTo("t-java-9:1");
      }
      List<Map<String, Object>> logs = accessLogs(capture.lines());
      Assertions.assertEquals(4, logs.size());
      for (Map<String, Object> log : logs) {
        Assertions.assertEquals(1, log.get("step"));
      }
    }
  }

  /**
   * 验证 200、404、500 响应对应 INFO、WARN、ERROR 访问日志级别且消息含方法、路径、状态与耗时。
   *
   * @throws Exception 解析日志 JSON 失败
   */
  @Test
  void accessLogLevelFollowsStatus() throws Exception {
    WebTestClient client = webTestClient();
    try (LogCapture capture = new LogCapture()) {
      client.get().uri("/api/v1/status200").exchange().expectStatus().isOk();
      client.get().uri("/api/v1/status404").exchange().expectStatus().isNotFound();
      client.get().uri("/api/v1/status500").exchange().expectStatus().isEqualTo(500);
      List<Map<String, Object>> logs = accessLogs(capture.lines());
      Assertions.assertEquals(3, logs.size());
      Assertions.assertEquals("INFO", logs.get(0).get("level"));
      Assertions.assertEquals("WARN", logs.get(1).get("level"));
      Assertions.assertEquals("ERROR", logs.get(2).get("level"));
      String firstMessage = String.valueOf(logs.get(0).get("message"));
      Assertions.assertTrue(firstMessage.contains("method=GET"));
      Assertions.assertTrue(firstMessage.contains("path=/api/v1/status200"));
      Assertions.assertTrue(firstMessage.contains("status=200"));
      Assertions.assertTrue(firstMessage.contains("durationMs="));
      for (Map<String, Object> log : logs) {
        String message = String.valueOf(log.get("message"));
        Matcher matcher = Pattern.compile("durationMs=(\\d+)").matcher(message);
        Assertions.assertTrue(matcher.find(), message);
        Assertions.assertTrue(Long.parseLong(matcher.group(1)) >= 0);
      }
    }
  }

  /**
   * 验证健康检查成功响应不输出访问日志，且响应头回写请求携带的追踪值。
   *
   * @throws Exception 解析日志 JSON 失败
   */
  @Test
  void healthCheckSuccessSkipsAccessLog() throws Exception {
    WebTestClient client = webTestClient();
    try (LogCapture capture = new LogCapture()) {
      client
          .get()
          .uri("/api/v1/health")
          .header(TraceConstant.TRACE_ID_HEADER, "t-1")
          .header(TraceConstant.TRACE_STEP_HEADER, "4")
          .exchange()
          .expectStatus()
          .isOk()
          .expectHeader()
          .valueEquals(TraceConstant.TRACE_ID_HEADER, "t-1")
          .expectHeader()
          .valueEquals(TraceConstant.TRACE_STEP_HEADER, "4");
      Assertions.assertTrue(accessLogs(capture.lines()).isEmpty());
    }
  }

  /**
   * 从捕获日志中筛选访问日志并解析。
   *
   * @param lines 捕获的 JSON 日志行
   * @return 访问日志映射列表
   */
  @SuppressWarnings("unchecked")
  private List<Map<String, Object>> accessLogs(List<String> lines) {
    List<Map<String, Object>> result = new ArrayList<>();
    for (String line : lines) {
      Map<String, Object> parsed = mapper.readValue(line.strip(), Map.class);
      Object message = parsed.get("message");
      if (message instanceof String text && text.startsWith("request completed ")) {
        result.add(parsed);
      }
    }
    return result;
  }

  /** 测试控制器，回显追踪属性。 */
  @RestController
  static class EchoController {

    /**
     * 回显当前请求的追踪上下文。
     *
     * @param exchange 当前请求响应交换对象
     * @return 形如 traceId:step 的响应体
     */
    @GetMapping("/api/v1/echo")
    Mono<String> echo(ServerWebExchange exchange) {
      TraceContextDto trace = exchange.getAttribute(TraceConstant.TRACE_CONTEXT_ATTRIBUTE);
      return Mono.just(trace.traceId() + ":" + trace.step());
    }
  }

  /** 测试控制器，提供 200、404 与 500 响应端点。 */
  @RestController
  static class StatusController {

    /** 返回 200 响应。 */
    @GetMapping("/api/v1/status200")
    ResponseEntity<String> status200() {
      return ResponseEntity.ok("ok");
    }

    /** 返回 404 响应。 */
    @GetMapping("/api/v1/status404")
    ResponseEntity<String> status404() {
      return ResponseEntity.status(404).body("missing");
    }

    /** 返回 500 响应。 */
    @GetMapping("/api/v1/status500")
    ResponseEntity<String> status500() {
      return ResponseEntity.status(500).body("error");
    }
  }
}
