package com.wcow.platform;

import com.wcow.platform.common.logging.LogLevelResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;

/**
 * platform-app 统一启动入口。
 *
 * <p>合并后的单一 Spring Boot 进程同时承接健康检查、统一异常处理、MCP 代理与 LLM 工具端点， 默认监听端口由 application.yml 中的 server.port
 * 指定（8080）。
 */
@SpringBootApplication
public class PlatformApplication {

  /**
   * 应用主入口，解析日志级别后启动 Spring Boot 应用。
   *
   * @param args 命令行参数，原样透传给 SpringApplication
   */
  public static void main(String[] args) {
    String rawLevel = System.getenv(LogLevelResolver.ENV_KEY);
    String effectiveLevel = LogLevelResolver.apply();
    SpringApplication application = new SpringApplication(PlatformApplication.class);
    // 监听器在 Spring Boot 日志系统初始化后执行，确保级别提示日志按生效级别输出
    application.addListeners(new StartupLogListener(rawLevel, effectiveLevel));
    application.run(args);
  }

  /** 启动日志监听器：在日志系统就绪后输出非法级别提示与当前生效级别。 */
  private static final class StartupLogListener
      implements ApplicationListener<ApplicationEnvironmentPreparedEvent> {

    /** 环境变量 WCOW_LOG_LEVEL 原始值，可为 null。 */
    private final String rawLevel;

    /** 解析后的生效级别名。 */
    private final String effectiveLevel;

    /**
     * 构造启动日志监听器。
     *
     * @param rawLevel 环境变量原始值
     * @param effectiveLevel 解析后的生效级别名
     */
    StartupLogListener(String rawLevel, String effectiveLevel) {
      this.rawLevel = rawLevel;
      this.effectiveLevel = effectiveLevel;
    }

    /**
     * 输出启动级别日志。
     *
     * @param event 应用环境准备事件
     */
    @Override
    public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
      Logger logger = LoggerFactory.getLogger(PlatformApplication.class);
      // 非法配置先输出 WARN 提示已回退 INFO，再输出当前生效级别
      if (rawLevel != null
          && !rawLevel.strip().isEmpty()
          && !effectiveLevel.equalsIgnoreCase(rawLevel.strip())) {
        logger.warn("WCOW_LOG_LEVEL 非法，回退 INFO: {}", rawLevel);
      }
      logger.info("日志级别已生效: {}", effectiveLevel);
    }
  }
}
