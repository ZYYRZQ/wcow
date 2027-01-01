package com.wcow.platform.web;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.ErrorMessageDto;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.common.trace.TraceConstant;
import com.wcow.platform.common.trace.TraceContextDto;
import com.wcow.platform.support.LogCapture;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.MethodNotAllowedException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.UnsupportedMediaTypeStatusException;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link PlatformExceptionHandler} 的单元测试。
 *
 * <p>验证平台异常、状态码异常、参数校验失败与未预期异常均返回仅含 message 字段的 {@link ErrorMessageDto}，媒体类型为 {@code
 * application/json}，且 4xx 不额外记录 ERROR 日志、5xx 记录带 traceId、step 与 error 对象的 ERROR 日志。
 */
class PlatformExceptionHandlerTest {

  /** 用于解析日志 JSON 的 JsonMapper。 */
  private final JsonMapper mapper = JsonMapper.builder().build();

  /** 被测异常处理器。 */
  private final PlatformExceptionHandler handler = new PlatformExceptionHandler();

  /**
   * 构造携带指定追踪上下文的交换对象。
   *
   * @param traceId 追踪标识
   * @param step 步骤序号
   * @return 写入了追踪属性的交换对象
   */
  private MockServerWebExchange exchangeWithTrace(String traceId, long step) {
    MockServerWebExchange exchange =
        MockServerWebExchange.from(MockServerHttpRequest.get("/test").build());
    exchange
        .getAttributes()
        .put(TraceConstant.TRACE_CONTEXT_ATTRIBUTE, new TraceContextDto(traceId, step));
    return exchange;
  }

  /**
   * 验证 4xx 平台异常返回仅含 message 的错误响应且不额外记录 ERROR 日志。
   *
   * @throws Exception 解析日志 JSON 失败
   */
  @Test
  void platformExceptionNotFoundReturnsMessageWithoutErrorLog() throws Exception {
    MockServerWebExchange exchange = exchangeWithTrace("t-java-err", 1L);
    try (LogCapture capture = new LogCapture()) {
      ResponseEntity<ErrorMessageDto> response =
          handler.handlePlatformException(
              new PlatformException(ErrorCode.NOT_FOUND, "任务不存在"), exchange);
      Assertions.assertEquals(404, response.getStatusCode().value());
      Assertions.assertEquals(MediaType.APPLICATION_JSON, response.getHeaders().getContentType());
      ErrorMessageDto body = response.getBody();
      Assertions.assertNotNull(body);
      Assertions.assertEquals("任务不存在", body.message());
      Assertions.assertTrue(errorLogs(capture.lines()).isEmpty());
    }
  }

  /**
   * 验证 5xx 平台异常返回 500 错误响应并记录带 traceId、step 与 error 对象的 ERROR 日志。
   *
   * @throws Exception 解析日志 JSON 失败
   */
  @Test
  void platformExceptionInternalLogsErrorWithTraceContext() throws Exception {
    MockServerWebExchange exchange = exchangeWithTrace("t-java-err", 2L);
    try (LogCapture capture = new LogCapture()) {
      ResponseEntity<ErrorMessageDto> response =
          handler.handlePlatformException(
              new PlatformException(ErrorCode.INTERNAL, "内部错误"), exchange);
      Assertions.assertEquals(500, response.getStatusCode().value());
      Assertions.assertEquals(MediaType.APPLICATION_JSON, response.getHeaders().getContentType());
      ErrorMessageDto body = response.getBody();
      Assertions.assertNotNull(body);
      Assertions.assertEquals("内部错误", body.message());

      List<Map<String, Object>> logs = errorLogs(capture.lines());
      Assertions.assertEquals(1, logs.size());
      Assertions.assertEquals("t-java-err", logs.get(0).get("traceId"));
      Assertions.assertEquals(2, logs.get(0).get("step"));
      Assertions.assertNotNull(logs.get(0).get("error"));
    }
  }

  /**
   * 验证未预期异常被兜底为 500 并记录带 traceId、step 与 error 对象的 ERROR 日志。
   *
   * @throws Exception 解析日志 JSON 失败
   */
  @Test
  void unexpectedExceptionReturnsInternalAndLogsError() throws Exception {
    MockServerWebExchange exchange = exchangeWithTrace("t-java-14", 2L);
    try (LogCapture capture = new LogCapture()) {
      ResponseEntity<ErrorMessageDto> response =
          handler.handleUnexpected(new IllegalStateException("boom"), exchange);
      Assertions.assertEquals(500, response.getStatusCode().value());
      Assertions.assertEquals(MediaType.APPLICATION_JSON, response.getHeaders().getContentType());
      ErrorMessageDto body = response.getBody();
      Assertions.assertNotNull(body);
      Assertions.assertEquals("服务内部错误", body.message());

      List<Map<String, Object>> logs = errorLogs(capture.lines());
      Assertions.assertEquals(1, logs.size());
      Assertions.assertEquals("t-java-14", logs.get(0).get("traceId"));
      Assertions.assertEquals(2, logs.get(0).get("step"));
      Assertions.assertNotNull(logs.get(0).get("error"));
    }
  }

  /** 验证状态码异常按状态码映射默认错误消息。 */
  @Test
  void responseStatusExceptionMapsStatusToMessage() {
    ResponseEntity<ErrorMessageDto> notFound =
        handler.handleResponseStatus(new ResponseStatusException(HttpStatus.NOT_FOUND));
    Assertions.assertEquals(404, notFound.getStatusCode().value());
    Assertions.assertNotNull(notFound.getBody());
    Assertions.assertEquals("资源不存在", notFound.getBody().message());

    ResponseEntity<ErrorMessageDto> unavailable =
        handler.handleResponseStatus(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE));
    Assertions.assertEquals(503, unavailable.getStatusCode().value());
    Assertions.assertNotNull(unavailable.getBody());
    Assertions.assertEquals("服务内部错误", unavailable.getBody().message());
  }

  /** T16：ResponseStatusException 401 返回未登录，403 返回登录过期。 */
  @Test
  void responseStatusExceptionMapsAuthStatuses() {
    ResponseEntity<ErrorMessageDto> unauthorized =
        handler.handleResponseStatus(new ResponseStatusException(HttpStatus.UNAUTHORIZED));
    Assertions.assertEquals(401, unauthorized.getStatusCode().value());
    Assertions.assertNotNull(unauthorized.getBody());
    Assertions.assertEquals("未登录", unauthorized.getBody().message());

    ResponseEntity<ErrorMessageDto> forbidden =
        handler.handleResponseStatus(new ResponseStatusException(HttpStatus.FORBIDDEN));
    Assertions.assertEquals(403, forbidden.getStatusCode().value());
    Assertions.assertNotNull(forbidden.getBody());
    Assertions.assertEquals("登录过期", forbidden.getBody().message());
  }

  /** T18：405 状态异常返回请求方法不允许消息并保留 Allow 响应头。 */
  @Test
  void methodNotAllowedKeepsAllowHeader() {
    ResponseEntity<ErrorMessageDto> response =
        handler.handleResponseStatus(
            new MethodNotAllowedException("POST", List.of(HttpMethod.GET, HttpMethod.PUT)));
    Assertions.assertEquals(405, response.getStatusCode().value());
    Assertions.assertEquals(MediaType.APPLICATION_JSON, response.getHeaders().getContentType());
    Assertions.assertTrue(response.getHeaders().getAllow().contains(HttpMethod.GET));
    Assertions.assertTrue(response.getHeaders().getAllow().contains(HttpMethod.PUT));
    Assertions.assertNotNull(response.getBody());
    Assertions.assertEquals("请求方法不允许", response.getBody().message());
  }

  /** T17：415 状态异常返回不支持的媒体类型消息。 */
  @Test
  void unsupportedMediaTypeReturnsMessage() {
    ResponseEntity<ErrorMessageDto> response =
        handler.handleResponseStatus(new UnsupportedMediaTypeStatusException("application/json"));
    Assertions.assertEquals(415, response.getStatusCode().value());
    Assertions.assertEquals(MediaType.APPLICATION_JSON, response.getHeaders().getContentType());
    Assertions.assertNotNull(response.getBody());
    Assertions.assertEquals("不支持的媒体类型", response.getBody().message());
  }

  /** 验证请求体校验失败返回 400 与参数非法消息。 */
  @Test
  void validationFailureReturnsInvalidArgument() {
    WebTestClient client =
        WebTestClient.bindToController(new ValidateController())
            .controllerAdvice(new PlatformExceptionHandler())
            .webFilter(new TraceContextWebFilter())
            .build();

    client
        .post()
        .uri("/test/validate")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{}")
        .exchange()
        .expectStatus()
        .isBadRequest()
        .expectHeader()
        .contentType(MediaType.APPLICATION_JSON)
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("参数非法");
  }

  /**
   * 验证交换对象缺少追踪属性时兜底生成 32 位十六进制 traceId，并在日志中保持一致。
   *
   * @throws Exception 解析日志 JSON 失败
   */
  @Test
  void missingTraceAttributeFallsBackToGeneratedTraceId() throws Exception {
    MockServerWebExchange exchange =
        MockServerWebExchange.from(MockServerHttpRequest.get("/test").build());
    try (LogCapture capture = new LogCapture()) {
      ResponseEntity<ErrorMessageDto> response =
          handler.handleUnexpected(new IllegalStateException("boom"), exchange);
      Assertions.assertNotNull(response.getBody());
      Assertions.assertEquals("服务内部错误", response.getBody().message());
      TraceContextDto trace = exchange.getAttribute(TraceConstant.TRACE_CONTEXT_ATTRIBUTE);
      Assertions.assertNotNull(trace);
      Assertions.assertTrue(trace.traceId().matches("[0-9a-f]{32}"));
      List<Map<String, Object>> logs = errorLogs(capture.lines());
      Assertions.assertEquals(1, logs.size());
      Assertions.assertEquals(trace.traceId(), logs.get(0).get("traceId"));
      Assertions.assertEquals(1, logs.get(0).get("step"));
    }
  }

  /**
   * 从捕获日志中筛选 ERROR 级别日志并解析。
   *
   * @param lines 捕获的 JSON 日志行
   * @return ERROR 日志映射列表
   */
  @SuppressWarnings("unchecked")
  private List<Map<String, Object>> errorLogs(List<String> lines) {
    List<Map<String, Object>> result = new ArrayList<>();
    for (String line : lines) {
      Map<String, Object> parsed = mapper.readValue(line.strip(), Map.class);
      if ("ERROR".equals(parsed.get("level"))) {
        result.add(parsed);
      }
    }
    return result;
  }

  /** 测试用请求体载体。 */
  record ValidateRequest(@NotBlank String name) {}

  /** 测试用校验控制器，提供触发参数校验失败的端点。 */
  @RestController
  static class ValidateController {

    /**
     * 接收并校验请求体。
     *
     * @param request 请求体，name 字段不能为空白
     * @return 回显 name 字段
     */
    @PostMapping("/test/validate")
    Mono<Map<String, String>> validate(@Valid @RequestBody ValidateRequest request) {
      return Mono.just(Map.of("name", request.name()));
    }
  }
}
