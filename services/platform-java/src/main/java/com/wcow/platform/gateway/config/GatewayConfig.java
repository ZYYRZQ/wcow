package com.wcow.platform.gateway.config;

import java.time.Duration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * 网关核心配置。
 *
 * <p>注册全局唯一的 Jackson {@link ObjectMapper} 与带响应超时设置的 {@link WebClient.Builder}， 并启用 {@link
 * UpstreamProperties} 配置属性绑定。同时为 /mcp/{service} 与 /mcp/llm 提供转发与序列化基础能力。
 */
@Configuration
@EnableConfigurationProperties(UpstreamProperties.class)
public class GatewayConfig {

  /**
   * 提供全局唯一的 Jackson ObjectMapper Bean，供网关内 JSON 序列化与反序列化复用。
   *
   * @return 默认配置的 JsonMapper 实例
   */
  @Bean
  public ObjectMapper objectMapper() {
    return JsonMapper.builder().build();
  }

  /**
   * 提供 WebClient 构造器，底层 HttpClient 统一配置 30 秒响应超时。
   *
   * @return 预配置的 WebClient.Builder
   */
  @Bean
  public WebClient.Builder webClientBuilder() {
    HttpClient httpClient = HttpClient.create().responseTimeout(Duration.ofSeconds(30));
    return WebClient.builder().clientConnector(new ReactorClientHttpConnector(httpClient));
  }
}
