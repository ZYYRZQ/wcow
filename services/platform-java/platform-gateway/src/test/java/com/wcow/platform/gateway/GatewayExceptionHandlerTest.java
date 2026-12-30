package com.wcow.platform.gateway;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.ErrorDto;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.common.trace.TraceConstant;
import com.wcow.platform.common.trace.TraceContextDto;
import com.wcow.platform.gateway.web.GatewayExceptionHandler;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link GatewayExceptionHandler} 的单元测试。
 *
 * <p>验证平台异常与未知异常响应携带 exchange 追踪标识，且错误日志包含 traceId、step 与 error 对象。
 */
class GatewayExceptionHandlerTest {

  /** 用于解析日志 JSON 的 JsonMapper。 */
  private final JsonMapper mapper = JsonMapper.builder().build();

  /** 被测异常处理器。 */
  private final GatewayExceptionHandler handler = new GatewayExceptionHandler();

  /**
   * 验证两类异常响应 ErrorDto.traceId 与 exchange 属性一致，错误日志带同 traceId 与 step。
   *
   * @throws Exception 解析日志 JSON 失败
   */
  @Test
  @SuppressWarnings("unchecked")
  void responsesAndLogsUseExchangeTraceContext() throws Exception {
    MockServerWebExchange exchange =
        MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/test").build());
    exchange
        .getAttributes()
        .put(TraceConstant.TRACE_CONTEXT_ATTRIBUTE, new TraceContextDto("t-java-14", 2L));
    try (LogCapture capture = new LogCapture()) {
      ResponseEntity<ErrorDto> platform =
          handler.handlePlatformException(
              new PlatformException(ErrorCode.NOT_FOUND, "missing"), exchange);
      Assertions.assertEquals(404, platform.getStatusCode().value());
      Assertions.assertNotNull(platform.getBody());
      Assertions.assertEquals("t-java-14", platform.getBody().traceId());

      ResponseEntity<ErrorDto> unexpected =
          handler.handleUnexpected(new IllegalStateException("boom"), exchange);
      Assertions.assertEquals(500, unexpected.getStatusCode().value());
      Assertions.assertNotNull(unexpected.getBody());
      Assertions.assertEquals("t-java-14", unexpected.getBody().traceId());

      List<Map<String, Object>> errorLogs = new ArrayList<>();
      for (String line : capture.lines()) {
        Map<String, Object> parsed = mapper.readValue(line.strip(), Map.class);
        if ("ERROR".equals(parsed.get("level"))) {
          errorLogs.add(parsed);
        }
      }
      Assertions.assertEquals(2, errorLogs.size());
      for (Map<String, Object> log : errorLogs) {
        Assertions.assertEquals("t-java-14", log.get("traceId"));
        Assertions.assertEquals(2, log.get("step"));
        Assertions.assertNotNull(log.get("error"));
      }
    }
  }
}
