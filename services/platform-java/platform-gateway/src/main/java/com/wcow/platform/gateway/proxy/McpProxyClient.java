package com.wcow.platform.gateway.proxy;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.common.trace.TraceConstant;
import com.wcow.platform.common.trace.TraceContextDto;
import com.wcow.platform.gateway.config.UpstreamProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

/**
 * MCP 上游代理客户端。
 *
 * <p>根据服务名从配置中解析上游 URL，通过 WebClient 将 JSON-RPC 请求体转发到对应 MCP 服务， 并回传上游状态码、响应体、会话标识与内容类型。
 */
@Component
public class McpProxyClient {

  /** WebClient 构造器，已配置响应超时。 */
  private final WebClient.Builder webClientBuilder;

  /** 上游服务配置属性，提供服务名到 URL 的映射。 */
  private final UpstreamProperties properties;

  /**
   * 构造 MCP 代理客户端。
   *
   * @param webClientBuilder WebClient 构造器
   * @param properties 上游服务配置属性
   */
  public McpProxyClient(WebClient.Builder webClientBuilder, UpstreamProperties properties) {
    this.webClientBuilder = webClientBuilder;
    this.properties = properties;
  }

  /**
   * 将 MCP 请求转发至指定上游服务。
   *
   * @param service 上游服务名，用于在配置中查找 URL
   * @param body 原始请求体，可为 null
   * @param sessionId 客户端传入的 Mcp-Session-Id，可为空
   * @param accept 客户端传入的 Accept 头，可为空
   * @param protocolVersion 客户端传入的 MCP-Protocol-Version 头，可为空
   * @param trace 当前请求追踪上下文
   * @return 上游响应包装结果；服务名未配置时以 NOT_FOUND 异常结束
   */
  public Mono<ProxyResult> forward(
      String service,
      String body,
      String sessionId,
      String accept,
      String protocolVersion,
      TraceContextDto trace) {
    String url = properties.upstreams().get(service);
    // 未配置对应上游 URL 时返回 NOT_FOUND 平台异常
    if (!StringUtils.hasText(url)) {
      return Mono.error(new PlatformException(ErrorCode.NOT_FOUND, "未知 MCP 服务: " + service));
    }
    WebClient.RequestBodySpec spec =
        webClientBuilder
            .build()
            .post()
            .uri(url)
            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            // 优先透传客户端 Accept，缺失时使用默认的 JSON 与 SSE 组合
            .header(
                HttpHeaders.ACCEPT,
                StringUtils.hasText(accept) ? accept : "application/json, text/event-stream");
    // 向下游透传当前追踪标识，步骤序号加一表示下游调用步骤
    if (trace != null) {
      spec.header(TraceConstant.TRACE_ID_HEADER, trace.traceId());
      spec.header(TraceConstant.TRACE_STEP_HEADER, Long.toString(trace.step() + 1));
    }
    // 客户端携带会话标识时透传给上游
    if (StringUtils.hasText(sessionId)) {
      spec.header("Mcp-Session-Id", sessionId);
    }
    // 客户端携带协议版本时透传给上游
    if (StringUtils.hasText(protocolVersion)) {
      spec.header(McpProtocolConstant.HEADER, protocolVersion);
    }
    // 请求体为空时以空字符串转发，响应体缺失时按空字符串处理
    return spec.bodyValue(body == null ? "" : body).exchangeToMono(this::toResult);
  }

  /**
   * 将上游 HTTP 响应转换为代理响应包装结果。
   *
   * @param response 上游 HTTP 响应
   * @return 包含状态码、响应体、会话标识与内容类型的响应包装结果
   */
  private Mono<ProxyResult> toResult(ClientResponse response) {
    return response
        .bodyToMono(String.class)
        .defaultIfEmpty("")
        .map(responseBody -> toProxyResult(response, responseBody));
  }

  /**
   * 构造上游响应包装结果，内容类型缺失时默认为 application/json。
   *
   * @param response 上游 HTTP 响应
   * @param responseBody 上游响应体
   * @return 代理响应包装结果
   */
  private ProxyResult toProxyResult(ClientResponse response, String responseBody) {
    return new ProxyResult(
        response.statusCode().value(),
        responseBody,
        response.headers().asHttpHeaders().getFirst("Mcp-Session-Id"),
        // 上游未返回 Content-Type 时默认为 application/json
        response
            .headers()
            .contentType()
            .map(MediaType::toString)
            .orElse(MediaType.APPLICATION_JSON_VALUE));
  }
}
