package com.wcow.platform.app;

import com.wcow.platform.common.logging.LogLevelResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * platform-app 服务启动入口。
 *
 * <p>负责启动基于 Spring Boot 的平台应用进程，默认监听端口由 application.yml 中的 server.port 指定（8080）， 对外提供健康检查接口与统一异常处理。
 */
@SpringBootApplication
public class PlatformApplication {

  /**
   * 应用主入口，将控制权交给 Spring Boot 启动流程。
   *
   * @param args 命令行参数，原样透传给 SpringApplication
   */
  public static void main(String[] args) {
    String rawLevel = System.getenv(LogLevelResolver.ENV_KEY);
    String effectiveLevel = LogLevelResolver.apply();
    Logger logger = LoggerFactory.getLogger(PlatformApplication.class);
    // 非法配置先输出 WARN 提示已回退 INFO，再输出当前生效级别
    if (rawLevel != null
        && !rawLevel.strip().isEmpty()
        && !effectiveLevel.equalsIgnoreCase(rawLevel.strip())) {
      logger.warn("WCOW_LOG_LEVEL 非法，回退 INFO: {}", rawLevel);
    }
    logger.info("日志级别已生效: {}", effectiveLevel);
    SpringApplication.run(PlatformApplication.class, args);
  }
}
