package com.wcow.platform.gateway;

import com.wcow.platform.common.trace.TraceConstant;
import com.wcow.platform.gateway.contract.ToolCatalogGen;
import com.wcow.platform.gateway.llm.LlmToolController;
import com.wcow.platform.gateway.proxy.McpProtocolConstant;
import com.wcow.platform.gateway.web.GatewayExceptionHandler;
import com.wcow.platform.gateway.web.TraceContextWebFilter;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link LlmToolController} 的单元测试。
 *
 * <p>验证 /mcp/llm 端点的 tools/list、tools/call 与非法 JSON 请求处理行为。
 */
class LlmToolControllerTest {

  /** 测试用 Jackson ObjectMapper。 */
  private ObjectMapper objectMapper;

  /** 绑定控制器与异常处理器的测试客户端。 */
  private WebTestClient webTestClient;

  /** 每个测试前初始化 ObjectMapper 并构建 WebTestClient。 */
  @BeforeEach
  void setUp() {
    objectMapper = JsonMapper.builder().build();
    webTestClient =
        WebTestClient.bindToController(new LlmToolController(objectMapper))
            .controllerAdvice(new GatewayExceptionHandler())
            .webFilter(new TraceContextWebFilter())
            .build();
  }

  /**
   * 验证 tools/list 返回唯一的 llm_chat 工具，且输入输出 schema 与生成描述符一致。
   *
   * @throws Exception 解析响应体失败
   */
  @Test
  @SuppressWarnings("unchecked")
  void toolsListReturnsLlmChatDescriptor() throws Exception {
    byte[] body =
        webTestClient
            .post()
            .uri("/mcp/llm")
            .header(McpProtocolConstant.HEADER, McpProtocolConstant.VERSION)
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}")
            .exchange()
            .expectStatus()
            .isOk()
            .expectBody()
            .returnResult()
            .getResponseBody();

    Map<String, Object> response = objectMapper.readValue(body, Map.class);
    Map<String, Object> result = (Map<String, Object>) response.get("result");
    List<Map<String, Object>> tools = (List<Map<String, Object>>) result.get("tools");
    Assertions.assertEquals(1, tools.size());
    Map<String, Object> tool = tools.get(0);
    Assertions.assertEquals("llm_chat", tool.get("name"));
    Map<String, Object> descriptor =
        objectMapper.readValue(ToolCatalogGen.LLM_CHAT_DESCRIPTOR_JSON, Map.class);
    Assertions.assertEquals(descriptor.get("inputSchema"), tool.get("inputSchema"));
    Assertions.assertEquals(descriptor.get("outputSchema"), tool.get("outputSchema"));
  }

  /**
   * 验证 tools/call 返回 isError 为 true 且错误码为 NOT_IMPLEMENTED 的结果。
   *
   * @throws Exception 解析响应体失败
   */
  @Test
  @SuppressWarnings("unchecked")
  void toolsCallReturnsNotImplementedError() throws Exception {
    String request =
        "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\","
            + "\"params\":{\"name\":\"llm_chat\",\"arguments\":{}}}";
    byte[] body =
        webTestClient
            .post()
            .uri("/mcp/llm")
            .header(McpProtocolConstant.HEADER, McpProtocolConstant.VERSION)
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(request)
            .exchange()
            .expectStatus()
            .isOk()
            .expectBody()
            .returnResult()
            .getResponseBody();

    Map<String, Object> response = objectMapper.readValue(body, Map.class);
    Map<String, Object> result = (Map<String, Object>) response.get("result");
    Assertions.assertEquals(true, result.get("isError"));
    List<Map<String, Object>> content = (List<Map<String, Object>>) result.get("content");
    Map<String, Object> error =
        objectMapper.readValue((String) content.get(0).get("text"), Map.class);
    Assertions.assertEquals("NOT_IMPLEMENTED", error.get("code"));
    Assertions.assertEquals(false, error.get("retryable"));
  }

  /** 验证 initialize 携带统一协议版本时返回 200 且响应协议版本为统一版本。 */
  @Test
  void initializeWithUnifiedVersionReturnsUnifiedProtocolVersion() {
    String request =
        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\","
            + "\"params\":{\"protocolVersion\":\"2025-11-25\",\"capabilities\":{},"
            + "\"clientInfo\":{\"name\":\"wcow-test\",\"version\":\"0.1.0\"}}}";
    webTestClient
        .post()
        .uri("/mcp/llm")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(request)
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.result.protocolVersion")
        .isEqualTo(McpProtocolConstant.VERSION);
  }

  /** 验证 initialize 协议版本不匹配时返回 400 INVALID_ARGUMENT。 */
  @Test
  void initializeWithUnsupportedVersionReturnsInvalidArgument() {
    String request =
        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\","
            + "\"params\":{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},"
            + "\"clientInfo\":{\"name\":\"wcow-test\",\"version\":\"0.1.0\"}}}";
    webTestClient
        .post()
        .uri("/mcp/llm")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(request)
        .exchange()
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("INVALID_ARGUMENT");
  }

  /** 验证 initialize 缺少协议版本时返回 400 INVALID_ARGUMENT。 */
  @Test
  void initializeWithoutProtocolVersionReturnsInvalidArgument() {
    String request =
        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\","
            + "\"params\":{\"capabilities\":{},"
            + "\"clientInfo\":{\"name\":\"wcow-test\",\"version\":\"0.1.0\"}}}";
    webTestClient
        .post()
        .uri("/mcp/llm")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(request)
        .exchange()
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("INVALID_ARGUMENT");
  }

  /** 验证非 initialize 请求缺少协议版本头时返回 400 INVALID_ARGUMENT。 */
  @Test
  void nonInitializeWithoutProtocolVersionHeaderReturnsInvalidArgument() {
    webTestClient
        .post()
        .uri("/mcp/llm")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}")
        .exchange()
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("INVALID_ARGUMENT");
  }

  /** 验证非 initialize 请求携带错误协议版本头时返回 400 INVALID_ARGUMENT。 */
  @Test
  void nonInitializeWithUnsupportedProtocolVersionHeaderReturnsInvalidArgument() {
    webTestClient
        .post()
        .uri("/mcp/llm")
        .header(McpProtocolConstant.HEADER, "2025-06-18")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}")
        .exchange()
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("INVALID_ARGUMENT");
  }

  /** 验证非法 JSON 请求体返回 400 的 INVALID_ARGUMENT 错误响应。 */
  @Test
  void invalidJsonReturnsInvalidArgument() {
    webTestClient
        .post()
        .uri("/mcp/llm")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("not-json")
        .exchange()
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("INVALID_ARGUMENT");
  }

  /**
   * 验证未知方法与 tools/call 的错误载体 traceId 使用请求追踪值，JSON-RPC 结构保持不变。
   *
   * @throws Exception 解析响应体失败
   */
  @Test
  @SuppressWarnings("unchecked")
  void errorPayloadsReuseRequestTraceId() throws Exception {
    webTestClient
        .post()
        .uri("/mcp/llm")
        .header(TraceConstant.TRACE_ID_HEADER, "t-java-15")
        .header(McpProtocolConstant.HEADER, McpProtocolConstant.VERSION)
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"unknown/method\"}")
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.jsonrpc")
        .isEqualTo("2.0")
        .jsonPath("$.id")
        .isEqualTo(9)
        .jsonPath("$.error.code")
        .isEqualTo(-32601)
        .jsonPath("$.error.data.traceId")
        .isEqualTo("t-java-15");

    String callBody =
        "{\"jsonrpc\":\"2.0\",\"id\":10,\"method\":\"tools/call\","
            + "\"params\":{\"name\":\"llm_chat\",\"arguments\":{}}}";
    byte[] body =
        webTestClient
            .post()
            .uri("/mcp/llm")
            .header(TraceConstant.TRACE_ID_HEADER, "t-java-15")
            .header(McpProtocolConstant.HEADER, McpProtocolConstant.VERSION)
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(callBody)
            .exchange()
            .expectStatus()
            .isOk()
            .expectBody()
            .returnResult()
            .getResponseBody();
    Map<String, Object> response = objectMapper.readValue(body, Map.class);
    Map<String, Object> result = (Map<String, Object>) response.get("result");
    List<Map<String, Object>> content = (List<Map<String, Object>>) result.get("content");
    Map<String, Object> error =
        objectMapper.readValue((String) content.get(0).get("text"), Map.class);
    Assertions.assertEquals("t-java-15", error.get("traceId"));
    Assertions.assertEquals("NOT_IMPLEMENTED", error.get("code"));
  }
}
