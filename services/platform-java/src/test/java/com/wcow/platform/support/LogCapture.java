package com.wcow.platform.support;

import com.wcow.platform.logging.JsonLogLayout;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;

/**
 * 测试用日志捕获器。
 *
 * <p>将根日志器输出经 platform-app 的 JsonLogLayout 序列化后收集到内存列表，便于断言日志 JSON 内容。
 */
public final class LogCapture implements AutoCloseable {

  /** 捕获到的单行 JSON 日志列表。 */
  private final List<String> lines = new ArrayList<>();

  /** 捕获 Appender。 */
  private final AbstractAppender appender;

  /** Log4j2 上下文。 */
  private final LoggerContext context;

  /** 挂载捕获 Appender 并将根日志级别调整为 ALL。 */
  public LogCapture() {
    context = (LoggerContext) LogManager.getContext(false);
    Configuration configuration = context.getConfiguration();
    JsonLogLayout layout = JsonLogLayout.createLayout("platform-app", StandardCharsets.UTF_8);
    appender =
        new AbstractAppender("platform-capture", null, layout, true, null) {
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

  /**
   * 返回捕获到的 JSON 日志行。
   *
   * @return 日志行列表
   */
  public List<String> lines() {
    return lines;
  }

  /** 卸载捕获 Appender 并清空日志列表。 */
  @Override
  public void close() {
    context
        .getConfiguration()
        .getLoggerConfig(LogManager.ROOT_LOGGER_NAME)
        .removeAppender("platform-capture");
    appender.stop();
    context.updateLoggers();
    lines.clear();
  }
}
