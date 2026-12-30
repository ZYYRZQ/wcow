package com.wcow.platform.gateway.logging;

import com.wcow.platform.common.trace.TraceConstant;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.ThreadContext;
import org.apache.logging.log4j.core.impl.Log4jLogEvent;
import org.apache.logging.log4j.message.SimpleMessage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * platform-gateway {@link JsonLogLayout} 的单元测试。
 *
 * <p>验证带追踪上下文的普通日志、异常日志的 JSON 字段，以及运行时无 Logback。
 */
class JsonLogLayoutTest {

  /** 待测 JSON 布局，service 固定为 platform-gateway。 */
  private final JsonLogLayout layout =
      JsonLogLayout.createLayout("platform-gateway", StandardCharsets.UTF_8);

  /** 用于解析布局输出 JSON 的 JsonMapper。 */
  private final JsonMapper mapper = JsonMapper.builder().build();

  /** 每个用例结束后清理线程上下文，避免影响其他用例。 */
  @AfterEach
  void clearContext() {
    ThreadContext.clearAll();
  }

  /**
   * 验证带 traceId 与 step 的日志输出符合 schema，step 为数字类型。
   *
   * @throws Exception 解析 JSON 失败
   */
  @Test
  @SuppressWarnings("unchecked")
  void serializesLogWithTraceContext() throws Exception {
    ThreadContext.put(TraceConstant.TRACE_ID_CONTEXT_KEY, "t-java-16");
    ThreadContext.put(TraceConstant.TRACE_STEP_CONTEXT_KEY, "5");
    Log4jLogEvent event =
        Log4jLogEvent.newBuilder()
            .setLoggerName("com.wcow.platform.gateway.Test")
            .setLevel(Level.WARN)
            .setMessage(new SimpleMessage("gateway log"))
            .setTimeMillis(System.currentTimeMillis())
            .build();

    String output = layout.toSerializable(event);
    Assertions.assertEquals(1, output.lines().count());
    Map<String, Object> json = mapper.readValue(output.strip(), Map.class);
    Assertions.assertEquals("WARN", json.get("level"));
    Assertions.assertEquals("platform-gateway", json.get("service"));
    Assertions.assertEquals("t-java-16", json.get("traceId"));
    Assertions.assertEquals(5, json.get("step"));
    Assertions.assertTrue(
        String.valueOf(json.get("timestamp"))
            .matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}\\+08:00"));
    Assertions.assertFalse(json.containsKey("env"));
  }

  /**
   * 验证异常日志输出 error 对象且 trace 字段成对出现。
   *
   * @throws Exception 解析 JSON 失败
   */
  @Test
  @SuppressWarnings("unchecked")
  void serializesErrorLog() throws Exception {
    ThreadContext.put(TraceConstant.TRACE_ID_CONTEXT_KEY, "t-java-16");
    ThreadContext.put(TraceConstant.TRACE_STEP_CONTEXT_KEY, "5");
    Log4jLogEvent event =
        Log4jLogEvent.newBuilder()
            .setLoggerName("com.wcow.platform.gateway.Test")
            .setLevel(Level.ERROR)
            .setMessage(new SimpleMessage("failed"))
            .setThrown(new IllegalArgumentException("broken"))
            .setTimeMillis(System.currentTimeMillis())
            .build();

    String output = layout.toSerializable(event);
    Map<String, Object> json = mapper.readValue(output.strip(), Map.class);
    Map<String, Object> error = (Map<String, Object>) json.get("error");
    Assertions.assertEquals("java.lang.IllegalArgumentException", error.get("type"));
    Assertions.assertEquals("broken", error.get("message"));
    Assertions.assertNotNull(error.get("stack"));
  }

  /** 验证运行时类路径不存在 Logback，SLF4J 绑定为 Log4j2。 */
  @Test
  void runtimeUsesLog4j2WithoutLogback() {
    Assertions.assertThrows(
        ClassNotFoundException.class, () -> Class.forName("ch.qos.logback.classic.Logger"));
    String factory = LoggerFactory.getILoggerFactory().getClass().getName();
    Assertions.assertTrue(factory.contains("Log4j"), factory);
  }
}
