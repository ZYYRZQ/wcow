package com.wcow.platform.app;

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
    SpringApplication.run(PlatformApplication.class, args);
  }
}
