package com.wcow.platform.gateway;

import com.wcow.platform.common.error.ErrorDto;
import com.wcow.platform.gateway.error.McpErrorNormalizer;
import io.netty.handler.timeout.ReadTimeoutException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link McpErrorNormalizer} 的单元测试。
 *
 * <p>覆盖统一错误保留、纯文本工具错误改写、JSON-RPC 错误码映射、异常超时映射与上游状态码映射。
 */
class McpErrorNormalizerTest {

  /** 测试用 Jackson ObjectMapper。 */
  private final ObjectMapper objectMapper = JsonMapper.builder().build();

  /** 被测的错误归一化组件。 */
  private final McpErrorNormalizer normalizer = new McpErrorNormalizer(objectMapper);

  /** 验证已是平台统一错误结构的工具错误文本保持原样不被改写。 */
  @Test
  void normalizeToolResultKeepsUnifiedError() {
    String unified =
        "{\"code\":\"NOT_IMPLEMENTED\",\"message\":\"read_file is not implemented\","
            + "\"traceId\":\"trace-1\",\"retryable\":false,\"details\":null}";
    String body = toolResult(unified);
    String result = normalizer.normalizeToolResult("mcp-code", body, "t-java-13");
    Assertions.assertEquals(body, result);
  }

  /**
   * 验证纯文本工具错误被改写为 UPSTREAM_ERROR 结构的 JSON 文本。
   *
   * @throws Exception 解析改写结果失败
   */
  @Test
  @SuppressWarnings("unchecked")
  void normalizeToolResultRewritesPlainTextError() throws Exception {
    String body = toolResult("boom");
    String result = normalizer.normalizeToolResult("mcp-code", body, "t-java-13");
    Map<String, Object> root = objectMapper.readValue(result, Map.class);
    Map<String, Object> resultNode = (Map<String, Object>) root.get("result");
    List<Map<String, Object>> content = (List<Map<String, Object>>) resultNode.get("content");
    Map<String, Object> error =
        objectMapper.readValue((String) content.get(0).get("text"), Map.class);
    Assertions.assertEquals("UPSTREAM_ERROR", error.get("code"));
    Assertions.assertEquals(true, error.get("retryable"));
    Assertions.assertEquals("t-java-13", error.get("traceId"));
  }

  /**
   * 验证 JSON-RPC 参数非法错误码 -32602 映射为 INVALID_ARGUMENT。
   *
   * @throws Exception 解析归一化结果失败
   */
  @Test
  @SuppressWarnings("unchecked")
  void normalizeJsonRpcErrorMapsInvalidParams() throws Exception {
    String body =
        "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32602,\"message\":\"invalid params\"}}";
    String result = normalizer.normalizeJsonRpcError("mcp-code", body, "t-java-13");
    Map<String, Object> root = objectMapper.readValue(result, Map.class);
    Map<String, Object> error = (Map<String, Object>) root.get("error");
    Map<String, Object> data = (Map<String, Object>) error.get("data");
    Assertions.assertEquals("INVALID_ARGUMENT", data.get("code"));
    Assertions.assertEquals(false, data.get("retryable"));
    Assertions.assertEquals("t-java-13", data.get("traceId"));
  }

  /** 验证读超时异常映射为可重试的 TIMEOUT 错误。 */
  @Test
  void fromExceptionMapsTimeout() {
    ErrorDto dto = normalizer.fromException("mcp-code", ReadTimeoutException.INSTANCE, "t-java-13");
    Assertions.assertEquals("TIMEOUT", dto.code());
    Assertions.assertEquals(true, dto.retryable());
    Assertions.assertEquals("t-java-13", dto.traceId());
  }

  /** 验证上游 HTTP 错误状态码映射为可重试的 UPSTREAM_ERROR 错误。 */
  @Test
  void fromUpstreamStatusMapsUpstreamError() {
    ErrorDto dto = normalizer.fromUpstreamStatus("mcp-code", 503, "bad gateway", "t-java-13");
    Assertions.assertEquals("UPSTREAM_ERROR", dto.code());
    Assertions.assertEquals(true, dto.retryable());
    Assertions.assertEquals("t-java-13", dto.traceId());
  }

  /** 验证四个归一化方法均使用传入 traceId 而非随机 UUID。 */
  @Test
  void allMethodsReuseProvidedTraceId() {
    String traceId = "t-java-13";
    ErrorDto fromException =
        normalizer.fromException("mcp-code", new IllegalStateException("boom"), traceId);
    ErrorDto fromUpstream = normalizer.fromUpstreamStatus("mcp-code", 500, "bad", traceId);
    ErrorDto upstream = normalizer.upstreamError("mcp-code", "bad", 500, traceId);
    Assertions.assertEquals(traceId, fromException.traceId());
    Assertions.assertEquals(traceId, fromUpstream.traceId());
    Assertions.assertEquals(traceId, upstream.traceId());
  }

  /**
   * 构造包含 isError 与指定文本内容的 JSON-RPC 工具响应。
   *
   * @param text content 首项的 text 字段值
   * @return JSON-RPC 响应 JSON 字符串
   */
  private String toolResult(String text) {
    try {
      Map<String, Object> contentItem = Map.of("type", "text", "text", text);
      Map<String, Object> result = Map.of("content", List.of(contentItem), "isError", true);
      Map<String, Object> response = Map.of("jsonrpc", "2.0", "id", 2, "result", result);
      return objectMapper.writeValueAsString(response);
    } catch (Exception exception) {
      throw new IllegalStateException(exception);
    }
  }
}
