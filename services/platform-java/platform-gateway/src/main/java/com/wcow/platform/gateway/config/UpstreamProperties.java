package com.wcow.platform.gateway.config;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 网关上游 MCP 服务配置属性。
 *
 * <p>绑定配置前缀 wcow.gateway，其中 upstreams 为服务名到上游 MCP 端点 URL 的映射， 例如配置项
 * wcow.gateway.upstreams.mcp-code。
 *
 * @param upstreams 上游服务名到 MCP 端点 URL 的映射
 */
@ConfigurationProperties(prefix = "wcow.gateway")
public record UpstreamProperties(Map<String, String> upstreams) {}
