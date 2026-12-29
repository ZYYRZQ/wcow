package com.wcow.platform.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * platform-gateway 服务启动入口。
 *
 * <p>负责启动响应式网关进程，默认监听端口由 application.yml 中的 server.port 指定（8081）， 对外提供 MCP 代理端点与 LLM 工具 MCP 端点。
 */
@SpringBootApplication
public class GatewayApplication {

  /**
   * 应用主入口，将控制权交给 Spring Boot 启动流程。
   *
   * @param args 命令行参数，原样透传给 SpringApplication
   */
  public static void main(String[] args) {
    SpringApplication.run(GatewayApplication.class, args);
  }
}
