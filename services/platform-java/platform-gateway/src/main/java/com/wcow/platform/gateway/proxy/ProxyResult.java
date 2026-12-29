package com.wcow.platform.gateway.proxy;

/**
 * 上游 MCP 响应包装载体，仅在网关内部使用，不对外暴露。
 *
 * @param status 上游 HTTP 状态码
 * @param body 上游响应体原文
 * @param sessionId 上游返回的 Mcp-Session-Id，可为 null
 * @param contentType 上游响应内容类型，缺失时为 application/json
 */
public record ProxyResult(int status, String body, String sessionId, String contentType) {}
