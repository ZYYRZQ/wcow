package com.wcow.platform.gateway.logging;

import com.wcow.platform.common.trace.TraceConstant;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import org.apache.logging.log4j.ThreadContext;
import org.apache.logging.log4j.core.Layout;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.config.Node;
import org.apache.logging.log4j.core.config.plugins.Plugin;
import org.apache.logging.log4j.core.config.plugins.PluginAttribute;
import org.apache.logging.log4j.core.config.plugins.PluginFactory;
import org.apache.logging.log4j.core.layout.AbstractStringLayout;

/**
 * platform-gateway 统一 JSON 日志布局。
 *
 * <p>将 Log4j2 日志事件序列化为单行 JSON，字段顺序固定为 timestamp、level、service、traceId、step、logger、message、error；
 * 时间固定按 +08:00 输出毫秒精度，trace 字段取自 ThreadContext，异常以结构化 error 对象输出。
 */
@Plugin(
    name = "JsonLogLayout",
    category = Node.CATEGORY,
    elementType = Layout.ELEMENT_TYPE,
    printObject = true)
public class JsonLogLayout extends AbstractStringLayout {

  /** 固定 +08:00 时区的毫秒时间戳格式。 */
  private static final DateTimeFormatter TIMESTAMP_FORMATTER =
      DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX");

  /** 东八区固定偏移量。 */
  private static final ZoneOffset OFFSET = ZoneOffset.ofHours(8);

  /** 日志中的 service 字段固定值。 */
  private final String service;

  /**
   * 构造 JSON 日志布局。
   *
   * @param service 服务标识，写入每条日志的 service 字段
   * @param charset 输出字符集
   */
  private JsonLogLayout(String service, Charset charset) {
    super(charset);
    this.service = service;
  }

  /**
   * Log4j2 插件工厂方法，从配置属性创建布局实例。
   *
   * @param service 配置中的 service 属性
   * @param charset 配置中的 charset 属性，缺失时使用 UTF-8
   * @return 布局实例
   */
  @PluginFactory
  public static JsonLogLayout createLayout(
      @PluginAttribute(value = "service", defaultString = "") String service,
      @PluginAttribute(value = "charset") Charset charset) {
    return new JsonLogLayout(service, charset == null ? StandardCharsets.UTF_8 : charset);
  }

  /**
   * 将日志事件序列化为单行 JSON 字符串。
   *
   * @param event Log4j2 日志事件
   * @return 以换行符结尾的单行 JSON 字符串
   */
  @Override
  public String toSerializable(LogEvent event) {
    StringBuilder builder = new StringBuilder(256);
    builder.append('{');
    appendStringField(builder, "timestamp", formatTimestamp(event.getTimeMillis()), true);
    appendStringField(builder, "level", normalizeLevel(event), false);
    appendStringField(builder, "service", service, false);

    String traceId = ThreadContext.get(TraceConstant.TRACE_ID_CONTEXT_KEY);
    String stepText = ThreadContext.get(TraceConstant.TRACE_STEP_CONTEXT_KEY);
    Long step = parseStep(stepText);
    // traceId 与 step 均合法时才成对输出，否则两字段都省略
    if (traceId != null && !traceId.strip().isEmpty() && step != null) {
      appendStringField(builder, "traceId", traceId.strip(), false);
      builder.append(",\"step\":").append(step);
    }

    String loggerName = event.getLoggerName();
    if (loggerName != null && !loggerName.strip().isEmpty()) {
      appendStringField(builder, "logger", loggerName, false);
    }

    String message = event.getMessage() == null ? "" : event.getMessage().getFormattedMessage();
    appendStringField(builder, "message", message == null ? "" : message, false);

    Throwable thrown = event.getThrown();
    if (thrown != null) {
      appendErrorField(builder, thrown);
    }
    builder.append("}\n");
    return builder.toString();
  }

  /**
   * 将日志级别归一为契约允许的取值。
   *
   * @param event 日志事件
   * @return DEBUG、INFO、WARN 或 ERROR
   */
  private String normalizeLevel(LogEvent event) {
    String name = event.getLevel() == null ? "INFO" : event.getLevel().name();
    return switch (name) {
      case "TRACE" -> "DEBUG";
      case "FATAL" -> "ERROR";
      case "DEBUG", "INFO", "WARN", "ERROR" -> name;
      default -> "INFO";
    };
  }

  /**
   * 将毫秒时间戳格式化为 +08:00 的毫秒字符串。
   *
   * @param timeMillis 事件时间毫秒值
   * @return 形如 yyyy-MM-dd'T'HH:mm:ss.SSS+08:00 的字符串
   */
  private String formatTimestamp(long timeMillis) {
    return Instant.ofEpochMilli(timeMillis).atOffset(OFFSET).format(TIMESTAMP_FORMATTER);
  }

  /**
   * 解析 ThreadContext 中的步骤序号。
   *
   * @param value 步骤字符串
   * @return 大于 0 的 long 值；缺失或非法时返回 null
   */
  private Long parseStep(String value) {
    if (value == null || value.strip().isEmpty()) {
      return null;
    }
    try {
      long step = Long.parseLong(value.strip());
      return step > 0 ? step : null;
    } catch (NumberFormatException exception) {
      return null;
    }
  }

  /**
   * 追加结构化 error 对象。
   *
   * @param builder JSON 构建器
   * @param thrown 异常对象
   */
  private void appendErrorField(StringBuilder builder, Throwable thrown) {
    String type = thrown.getClass().getName();
    String rawMessage = thrown.getMessage();
    String errorMessage = rawMessage == null || rawMessage.strip().isEmpty() ? type : rawMessage;
    builder.append(",\"error\":{\"type\":");
    appendJsonString(builder, type);
    builder.append(",\"message\":");
    appendJsonString(builder, errorMessage);
    builder.append(",\"stack\":");
    StringWriter writer = new StringWriter();
    thrown.printStackTrace(new PrintWriter(writer));
    appendJsonString(builder, writer.toString());
    builder.append('}');
  }

  /**
   * 追加字符串字段。
   *
   * @param builder JSON 构建器
   * @param name 字段名
   * @param value 字段值
   * @param first 是否为对象首个字段
   */
  private void appendStringField(StringBuilder builder, String name, String value, boolean first) {
    if (!first) {
      builder.append(',');
    }
    builder.append('"').append(name).append("\":");
    appendJsonString(builder, value);
  }

  /**
   * 追加经过 JSON 转义的字符串值。
   *
   * @param builder JSON 构建器
   * @param value 原始字符串
   */
  private void appendJsonString(StringBuilder builder, String value) {
    builder.append('"');
    for (int index = 0; index < value.length(); index++) {
      char ch = value.charAt(index);
      switch (ch) {
        case '"' -> builder.append("\\\"");
        case '\\' -> builder.append("\\\\");
        case '\b' -> builder.append("\\b");
        case '\f' -> builder.append("\\f");
        case '\n' -> builder.append("\\n");
        case '\r' -> builder.append("\\r");
        case '\t' -> builder.append("\\t");
        default -> {
          if (ch < 0x20) {
            builder.append(String.format("\\u%04x", (int) ch));
          } else {
            builder.append(ch);
          }
        }
      }
    }
    builder.append('"');
  }
}
