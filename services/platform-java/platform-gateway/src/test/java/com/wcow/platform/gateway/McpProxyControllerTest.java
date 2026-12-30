package com.wcow.platform.gateway;

import com.wcow.platform.gateway.config.UpstreamProperties;
import com.wcow.platform.gateway.error.McpErrorNormalizer;
import com.wcow.platform.gateway.proxy.McpProtocolConstant;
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
 * <p>通过 mock 上游客户端，验证已知服务转发、会话与协议版本透传、未知服务直接拒绝、 协议版本校验失败不调用上游、以及上游错误状态映射为 UPSTREAM_ERROR 的行为。
 */
class McpProxyControllerTest {

  /** initialize 请求体模板，版本占位由测试用例填充。 */
  private static final String INITIALIZE_BODY_FORMAT =
      "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\","
          + "\"params\":{\"protocolVersion\":\"%s\",\"capabilities\":{},"
          + "\"clientInfo\":{\"name\":\"wcow-test\",\"version\":\"0.1.0\"}}}";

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

  /** 验证已知服务请求被转发，协议版本与会话标识透传上游，上游会话标识回传客户端。 */
  @Test
  void proxiesKnownServiceAndPassesSessionId() {
    Mockito.when(
            client.forward(
                Mockito.eq("mcp-code"),
                Mockito.anyString(),
                Mockito.eq("s1"),
                Mockito.anyString(),
                Mockito.eq(McpProtocolConstant.VERSION)))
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
        .header(McpProtocolConstant.HEADER, McpProtocolConstant.VERSION)
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{}")
        .exchange()
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals("Mcp-Session-Id", "s2")
        .expectBody()
        .json("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}");

    Mockito.verify(client)
        .forward(
            "mcp-code",
            "{}",
            "s1",
            "application/json, text/event-stream",
            McpProtocolConstant.VERSION);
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
                Mockito.eq("mcp-code"),
                Mockito.anyString(),
                Mockito.any(),
                Mockito.anyString(),
                Mockito.eq(McpProtocolConstant.VERSION)))
        .thenReturn(Mono.just(new ProxyResult(503, "bad gateway", null, "text/plain")));

    webTestClient
        .post()
        .uri("/mcp/mcp-code")
        .header(McpProtocolConstant.HEADER, McpProtocolConstant.VERSION)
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

  /** 验证 initialize 携带统一版本时正常转发，且无需请求头。 */
  @Test
  void initializeWithUnifiedVersionProxiesToUpstream() {
    String body = INITIALIZE_BODY_FORMAT.formatted(McpProtocolConstant.VERSION);
    Mockito.when(
            client.forward(
                Mockito.eq("mcp-code"),
                Mockito.eq(body),
                Mockito.isNull(),
                Mockito.anyString(),
                Mockito.isNull()))
        .thenReturn(
            Mono.just(
                new ProxyResult(
                    200,
                    "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-11-25\"}}",
                    "s1",
                    "application/json")));

    webTestClient
        .post()
        .uri("/mcp/mcp-code")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(body)
        .exchange()
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals("Mcp-Session-Id", "s1")
        .expectBody()
        .jsonPath("$.result.protocolVersion")
        .isEqualTo(McpProtocolConstant.VERSION);

    Mockito.verify(client)
        .forward("mcp-code", body, null, "application/json, text/event-stream", null);
  }

  /** 验证 initialize 协议版本不匹配时返回 400，且不调用上游。 */
  @Test
  void initializeWithUnsupportedVersionReturnsInvalidArgument() {
    String body = INITIALIZE_BODY_FORMAT.formatted("2025-06-18");

    webTestClient
        .post()
        .uri("/mcp/mcp-code")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(body)
        .exchange()
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("INVALID_ARGUMENT");

    Mockito.verifyNoInteractions(client);
  }

  /** 验证非 initialize 请求缺少协议版本头时返回 400，且不调用上游。 */
  @Test
  void nonInitializeWithoutProtocolVersionHeaderReturnsInvalidArgument() {
    webTestClient
        .post()
        .uri("/mcp/mcp-code")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}")
        .exchange()
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("INVALID_ARGUMENT");

    Mockito.verifyNoInteractions(client);
  }

  /** 验证非 initialize 请求携带错误协议版本头时返回 400，且不调用上游。 */
  @Test
  void nonInitializeWithUnsupportedProtocolVersionHeaderReturnsInvalidArgument() {
    webTestClient
        .post()
        .uri("/mcp/mcp-code")
        .header(McpProtocolConstant.HEADER, "2025-06-18")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}")
        .exchange()
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("INVALID_ARGUMENT");

    Mockito.verifyNoInteractions(client);
  }
}
