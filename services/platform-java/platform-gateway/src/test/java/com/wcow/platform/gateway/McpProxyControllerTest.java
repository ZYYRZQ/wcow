package com.wcow.platform.gateway;

import com.wcow.platform.gateway.config.UpstreamProperties;
import com.wcow.platform.gateway.error.McpErrorNormalizer;
import com.wcow.platform.gateway.proxy.McpProxyClient;
import com.wcow.platform.gateway.proxy.McpProxyController;
import com.wcow.platform.gateway.proxy.ProxyResult;
import com.wcow.platform.gateway.web.GatewayExceptionHandler;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link McpProxyController} 的单元测试。
 *
 * <p>通过 mock 上游客户端，验证已知服务转发与会话透传、未知服务直接拒绝、 以及上游错误状态映射为 UPSTREAM_ERROR 的行为。
 */
class McpProxyControllerTest {

  /** 被 mock 的上游转发客户端。 */
  private McpProxyClient client;

  /** 绑定控制器与异常处理器的测试客户端。 */
  private WebTestClient webTestClient;

  /** 每个测试前初始化 mock 客户端、上游配置与 WebTestClient。 */
  @BeforeEach
  void setUp() {
    ObjectMapper objectMapper = JsonMapper.builder().build();
    client = Mockito.mock(McpProxyClient.class);
    UpstreamProperties properties =
        new UpstreamProperties(
            Map.of(
                "mcp-code", "http://mcp-code:9101/mcp",
                "mcp-intel", "http://mcp-intel:9102/mcp",
                "mcp-sandbox", "http://mcp-sandbox:9103/mcp"));
    McpProxyController controller =
        new McpProxyController(
            client, new McpErrorNormalizer(objectMapper), properties, objectMapper);
    webTestClient =
        WebTestClient.bindToController(controller)
            .controllerAdvice(new GatewayExceptionHandler())
            .build();
  }

  /** 验证已知服务请求被转发，且客户端会话头透传给上游、上游会话头回传给客户端。 */
  @Test
  void proxiesKnownServiceAndPassesSessionId() {
    Mockito.when(
            client.forward(
                Mockito.eq("mcp-code"), Mockito.anyString(), Mockito.eq("s1"), Mockito.anyString()))
        .thenReturn(
            Mono.just(
                new ProxyResult(
                    200,
                    "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}",
                    "s2",
                    "application/json")));

    webTestClient
        .post()
        .uri("/mcp/mcp-code")
        .header("Mcp-Session-Id", "s1")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{}")
        .exchange()
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals("Mcp-Session-Id", "s2")
        .expectBody()
        .json("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}");

    Mockito.verify(client).forward("mcp-code", "{}", "s1", "application/json, text/event-stream");
  }

  /** 验证未知服务名直接返回 404 NOT_FOUND，且不会调用上游客户端。 */
  @Test
  void unknownServiceReturnsNotFoundWithoutUpstreamCall() {
    webTestClient
        .post()
        .uri("/mcp/unknown")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{}")
        .exchange()
        .expectStatus()
        .isNotFound()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("NOT_FOUND")
        .jsonPath("$.retryable")
        .isEqualTo(false);

    Mockito.verifyNoInteractions(client);
  }

  /** 验证上游返回 503 时映射为 502 UPSTREAM_ERROR 且可重试。 */
  @Test
  void upstreamErrorStatusMapsToUpstreamError() {
    Mockito.when(
            client.forward(
                Mockito.eq("mcp-code"), Mockito.anyString(), Mockito.any(), Mockito.anyString()))
        .thenReturn(Mono.just(new ProxyResult(503, "bad gateway", null, "text/plain")));

    webTestClient
        .post()
        .uri("/mcp/mcp-code")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{}")
        .exchange()
        .expectStatus()
        .isEqualTo(502)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("UPSTREAM_ERROR")
        .jsonPath("$.retryable")
        .isEqualTo(true);
  }
}
