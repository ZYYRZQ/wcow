package com.wcow.platform.app;

import com.wcow.platform.app.health.HealthController;
import com.wcow.platform.app.logging.JsonLogLayout;
import com.wcow.platform.app.web.GlobalExceptionHandler;
import com.wcow.platform.app.web.TraceIdFilter;
import com.wcow.platform.common.trace.TraceConstant;
import com.wcow.platform.common.trace.TraceContextDto;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link TraceIdFilter} 的单元测试。
 *
 * <p>验证请求头解析、响应头回写、线程上下文隔离与访问日志级别映射。
 */
class TraceIdFilterTest {

  /** 捕获的 JSON 日志行列表。 */
  private final List<String> lines = new ArrayList<>();

  /** 用于解析日志 JSON 的 JsonMapper。 */
  private final JsonMapper mapper = JsonMapper.builder().build();

  /** 测试期间挂载到根日志器的捕获 Appender。 */
  private AbstractAppender appender;

  /** 每个用例前挂载捕获 Appender，确保日志进入内存列表。 */
  @BeforeEach
  void attachAppender() {
    LoggerContext context = (LoggerContext) LogManager.getContext(false);
    Configuration configuration = context.getConfiguration();
    JsonLogLayout layout = JsonLogLayout.createLayout("platform-app", StandardCharsets.UTF_8);
    appender =
        new AbstractAppender("capture", null, layout, true, null) {
          @Override
          public void append(LogEvent event) {
            lines.add(layout.toSerializable(event));
          }
        };
    appender.start();
    configuration.addAppender(appender);
    LoggerConfig root = configuration.getLoggerConfig(LogManager.ROOT_LOGGER_NAME);
    root.setLevel(Level.ALL);
    root.addAppender(appender, Level.ALL, null);
    context.updateLoggers();
  }

  /** 每个用例后卸载捕获 Appender 并清空日志列表。 */
  @AfterEach
  void detachAppender() {
    LoggerContext context = (LoggerContext) LogManager.getContext(false);
    Configuration configuration = context.getConfiguration();
    configuration.getLoggerConfig(LogManager.ROOT_LOGGER_NAME).removeAppender("capture");
    appender.stop();
    context.updateLoggers();
    lines.clear();
  }

  /**
   * 构建独立 MockMvc，注册健康检查、测试控制器、全局异常处理器与追踪过滤器。
   *
   * @return MockMvc 实例
   */
  private MockMvc mockMvc() {
    return MockMvcBuilders.standaloneSetup(new HealthController(), new StatusController())
        .setControllerAdvice(new GlobalExceptionHandler())
        .addFilters(new TraceIdFilter())
        .build();
  }

  /**
   * 验证无请求头时生成 UUID 与 step=1，请求属性与访问日志携带同值。
   *
   * @throws Exception 请求执行异常
   */
  @Test
  void generatesTraceWhenHeadersMissing() throws Exception {
    MvcResult result =
        mockMvc()
            .perform(MockMvcRequestBuilders.get("/api/v1/test/ok"))
            .andExpect(MockMvcResultMatchers.status().isOk())
            .andExpect(
                MockMvcResultMatchers.header()
                    .string(
                        TraceConstant.TRACE_ID_HEADER,
                        org.hamcrest.Matchers.matchesPattern("[0-9a-f]{32}")))
            .andExpect(MockMvcResultMatchers.header().string(TraceConstant.TRACE_STEP_HEADER, "1"))
            .andReturn();

    String headerTraceId = result.getResponse().getHeader(TraceConstant.TRACE_ID_HEADER);
    TraceContextDto context =
        (TraceContextDto) result.getRequest().getAttribute(TraceConstant.TRACE_CONTEXT_ATTRIBUTE);
    Assertions.assertNotNull(context);
    Assertions.assertEquals(headerTraceId, context.traceId());
    Assertions.assertEquals(1L, context.step());

    Map<String, Object> accessLog = accessLogs().get(0);
    Assertions.assertEquals(headerTraceId, accessLog.get("traceId"));
    Assertions.assertEquals(1, accessLog.get("step"));
  }

  /**
   * 验证携带合法追踪请求头时原样复用并回写响应头。
   *
   * @throws Exception 请求执行异常
   */
  @Test
  void reusesValidTraceHeaders() throws Exception {
    mockMvc()
        .perform(
            MockMvcRequestBuilders.get("/api/v1/test/ok")
                .header(TraceConstant.TRACE_ID_HEADER, "t-java-2")
                .header(TraceConstant.TRACE_STEP_HEADER, "4"))
        .andExpect(MockMvcResultMatchers.status().isOk())
        .andExpect(MockMvcResultMatchers.header().string(TraceConstant.TRACE_ID_HEADER, "t-java-2"))
        .andExpect(MockMvcResultMatchers.header().string(TraceConstant.TRACE_STEP_HEADER, "4"));

    Map<String, Object> accessLog = accessLogs().get(0);
    Assertions.assertEquals("t-java-2", accessLog.get("traceId"));
    Assertions.assertEquals(4, accessLog.get("step"));
  }

  /**
   * 验证非法步骤请求头统一归一为 step=1。
   *
   * @throws Exception 请求执行异常
   */
  @Test
  void invalidStepHeadersFallBackToOne() throws Exception {
    for (String step : List.of("abc", "0", "-2", "99999999999999999999")) {
      lines.clear();
      mockMvc()
          .perform(
              MockMvcRequestBuilders.get("/api/v1/test/ok")
                  .header(TraceConstant.TRACE_ID_HEADER, "t-java-3")
                  .header(TraceConstant.TRACE_STEP_HEADER, step))
          .andExpect(MockMvcResultMatchers.header().string(TraceConstant.TRACE_STEP_HEADER, "1"));
      Map<String, Object> accessLog = accessLogs().get(0);
      Assertions.assertEquals(1, accessLog.get("step"), step);
    }
  }

  /**
   * 验证 200、404、500 响应分别输出 INFO、WARN、ERROR 级别访问日志。
   *
   * @throws Exception 请求执行异常
   */
  @Test
  void accessLogLevelFollowsStatus() throws Exception {
    mockMvc()
        .perform(MockMvcRequestBuilders.get("/api/v1/test/ok"))
        .andExpect(MockMvcResultMatchers.status().isOk());
    mockMvc()
        .perform(MockMvcRequestBuilders.get("/api/v1/test/not-found"))
        .andExpect(MockMvcResultMatchers.status().isNotFound());
    mockMvc()
        .perform(MockMvcRequestBuilders.get("/api/v1/test/error"))
        .andExpect(MockMvcResultMatchers.status().isInternalServerError());

    List<Map<String, Object>> logs = accessLogs();
    Assertions.assertEquals(3, logs.size());
    Assertions.assertEquals("INFO", logs.get(0).get("level"));
    Assertions.assertEquals("WARN", logs.get(1).get("level"));
    Assertions.assertEquals("ERROR", logs.get(2).get("level"));
    String message = String.valueOf(logs.get(0).get("message"));
    Assertions.assertTrue(message.contains("method=GET"));
    Assertions.assertTrue(message.contains("path=/api/v1/test/ok"));
    Assertions.assertTrue(message.contains("status=200"));
    Assertions.assertTrue(message.contains("durationMs="));
  }

  /**
   * 提取并解析捕获的访问日志行。
   *
   * @return 访问日志 JSON 映射列表
   */
  @SuppressWarnings("unchecked")
  private List<Map<String, Object>> accessLogs() {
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

  /** 测试专用控制器，提供 200、404 与 500 响应端点。 */
  @RestController
  static class StatusController {

    /** 返回 200 响应。 */
    @GetMapping("/api/v1/test/ok")
    ResponseEntity<Void> ok() {
      return ResponseEntity.ok().build();
    }

    /** 返回 404 响应。 */
    @GetMapping("/api/v1/test/not-found")
    ResponseEntity<Void> notFound() {
      return ResponseEntity.status(404).build();
    }

    /** 抛出未预期异常触发 500 响应。 */
    @GetMapping("/api/v1/test/error")
    void error() {
      throw new IllegalStateException("boom");
    }
  }
}
