package com.wcow.platform.app.logging;

import com.wcow.platform.common.trace.TraceConstant;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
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
 * platform-app {@link JsonLogLayout} 的单元测试。
 *
 * <p>验证带追踪上下文的普通日志、无上下文的异常日志以及运行时日志实现为 Log4j2 且无 Logback。
 */
class JsonLogLayoutTest {

  /** 待测 JSON 布局，service 固定为 platform-app。 */
  private final JsonLogLayout layout =
      JsonLogLayout.createLayout("platform-app", StandardCharsets.UTF_8);

  /** 用于解析布局输出 JSON 的 JsonMapper。 */
  private final JsonMapper mapper = JsonMapper.builder().build();

  /** 每个用例结束后清理线程上下文，避免影响其他用例。 */
  @AfterEach
  void clearContext() {
    ThreadContext.clearAll();
  }

  /**
   * 验证带 traceId 与 step 的 INFO 日志输出合法单行 JSON 且字段符合契约。
   *
   * @throws Exception 解析 JSON 失败
   */
  @Test
  @SuppressWarnings("unchecked")
  void serializesInfoLogWithTraceContext() throws Exception {
    ThreadContext.put(TraceConstant.TRACE_ID_CONTEXT_KEY, "t-java-4");
    ThreadContext.put(TraceConstant.TRACE_STEP_CONTEXT_KEY, "2");
    long timeMillis = Instant.parse("2026-12-30T02:00:00.123Z").toEpochMilli();
    Log4jLogEvent event =
        Log4jLogEvent.newBuilder()
            .setLoggerName("com.wcow.platform.app.Test")
            .setLevel(Level.INFO)
            .setMessage(new SimpleMessage("hello"))
            .setTimeMillis(timeMillis)
            .build();

    String output = layout.toSerializable(event);
    Assertions.assertTrue(output.endsWith("\n"));
    Assertions.assertEquals(1, output.lines().count());
    Map<String, Object> json = mapper.readValue(output.strip(), Map.class);
    Assertions.assertEquals("2026-12-30T10:00:00.123+08:00", json.get("timestamp"));
    Assertions.assertEquals("INFO", json.get("level"));
    Assertions.assertEquals("platform-app", json.get("service"));
    Assertions.assertEquals("t-java-4", json.get("traceId"));
    Assertions.assertEquals(2, json.get("step"));
    Assertions.assertEquals("hello", json.get("message"));
    Assertions.assertFalse(json.containsKey("env"));
  }

  /**
   * 验证无追踪上下文且带异常的错误日志输出 error 对象且不含 trace 字段。
   *
   * @throws Exception 解析 JSON 失败
   */
  @Test
  @SuppressWarnings("unchecked")
  void serializesErrorLogWithoutTraceContext() throws Exception {
    Log4jLogEvent event =
        Log4jLogEvent.newBuilder()
            .setLoggerName("com.wcow.platform.app.Test")
            .setLevel(Level.ERROR)
            .setMessage(new SimpleMessage("boom"))
            .setThrown(new IllegalStateException("bad"))
            .setTimeMillis(System.currentTimeMillis())
            .build();

    String output = layout.toSerializable(event);
    Map<String, Object> json = mapper.readValue(output.strip(), Map.class);
    Assertions.assertFalse(json.containsKey("traceId"));
    Assertions.assertFalse(json.containsKey("step"));
    Map<String, Object> error = (Map<String, Object>) json.get("error");
    Assertions.assertEquals("java.lang.IllegalStateException", error.get("type"));
    Assertions.assertEquals("bad", error.get("message"));
    Assertions.assertTrue(String.valueOf(error.get("stack")).contains("IllegalStateException"));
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
