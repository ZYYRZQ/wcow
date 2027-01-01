package com.wcow.platform.gateway.llm;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.ErrorDto;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.common.trace.TraceConstant;
import com.wcow.platform.common.trace.TraceContextDto;
import com.wcow.platform.gateway.contract.ToolCatalogGen;
import com.wcow.platform.gateway.proxy.McpProtocolConstant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

/**
 * 网关 LLM 工具 MCP 端点控制器。
 *
 * <p>在 /mcp/llm 上实现最小 JSON-RPC 协议子集：initialize、notifications/initialized、 tools/list 与
 * tools/call。其中 tools/list 返回由代码生成器产出的 llm_chat 工具描述符， tools/call 当前固定返回 NOT_IMPLEMENTED 错误。
 */
@RestController
public class LlmToolController {

  /** 全局 Jackson ObjectMapper，用于请求解析与响应序列化。 */
  private final ObjectMapper objectMapper;

  /**
   * 构造 LLM 工具控制器。
   *
   * @param objectMapper 全局 Jackson ObjectMapper
   */
  public LlmToolController(ObjectMapper objectMapper) {
    this.objectMapper = objectMapper;
  }

  /**
   * 处理 /mcp/llm 的 JSON-RPC 请求。
   *
   * @param body 原始 JSON-RPC 请求体，可为空
   * @param protocolVersion 请求头 MCP-Protocol-Version，可为空
   * @param exchange 当前请求响应交换对象
   * @return 响应实体；初始化与工具列表返回 200 JSON，通知返回 202，未知方法返回 JSON-RPC -32601 错误
   */
  @PostMapping("/mcp/llm")
  public Mono<ResponseEntity<String>> handle(
      @RequestBody(required = false) String body,
      @RequestHeader(value = McpProtocolConstant.HEADER, required = false) String protocolVersion,
      ServerWebExchange exchange) {
    TraceContextDto trace = resolveTrace(exchange);
    Map<String, Object> request = parseObject(body);
    // 请求体不是合法 JSON 对象时返回参数非法错误响应
    if (request == null) {
      return errorResponse(ErrorCode.INVALID_ARGUMENT, "请求体非法", trace);
    }
    Object id = request.get("id");
    Object methodValue = request.get("method");
    String method = methodValue instanceof String text ? text : "";
    try {
      // initialize 校验请求体协议版本，其余请求校验请求头协议版本
      validateProtocolVersion(request, method, protocolVersion);
      return switch (method) {
        // 初始化握手：返回协议版本、工具能力与网关服务信息
        case "initialize" ->
            Mono.just(
                jsonResponse(
                    id,
                    Map.of(
                        "protocolVersion", McpProtocolConstant.VERSION,
                        "capabilities", Map.of("tools", Map.of()),
                        "serverInfo", Map.of("name", "wcow-gateway", "version", "0.1.0"))));
        // 初始化完成通知：无需响应体，返回 202 Accepted
        case "notifications/initialized" ->
            Mono.just(ResponseEntity.status(HttpStatus.ACCEPTED).build());
        // 工具列表：仅暴露代码生成的 llm_chat 工具描述符
        case "tools/list" -> Mono.just(jsonResponse(id, Map.of("tools", List.of(descriptor()))));
        // 工具调用：当前未实现，固定返回 isError 为 true 的统一错误结构
        case "tools/call" -> Mono.just(jsonResponse(id, toolErrorResult(trace.traceId())));
        // 其他方法：返回 JSON-RPC Method not found 错误
        default ->
            Mono.just(
                jsonRpcError(
                    id, -32601, "Method not found", ErrorCode.INVALID_ARGUMENT, trace.traceId()));
      };
    } catch (PlatformException exception) {
      return errorResponse(exception.getCode(), exception.getMessage(), trace);
    }
  }

  /**
   * 构造 MCP 统一错误响应，错误载体保持 {@link ErrorDto} 结构不变。
   *
   * @param code 错误码
   * @param message 错误消息
   * @param trace 当前请求追踪上下文
   * @return 对应状态码与 JSON 错误载体的响应
   */
  private Mono<ResponseEntity<String>> errorResponse(
      ErrorCode code, String message, TraceContextDto trace) {
    ErrorDto dto = new ErrorDto(code.getCode(), message, trace.traceId(), code.isRetryable(), null);
    return Mono.just(
        ResponseEntity.status(code.getHttpStatus())
            .contentType(MediaType.APPLICATION_JSON)
            .body(writeJson(dto)));
  }

  /**
   * 从 exchange 属性读取追踪上下文，缺失时生成兜底上下文。
   *
   * @param exchange 当前请求响应交换对象
   * @return 追踪上下文
   */
  private TraceContextDto resolveTrace(ServerWebExchange exchange) {
    TraceContextDto trace = exchange.getAttribute(TraceConstant.TRACE_CONTEXT_ATTRIBUTE);
    if (trace != null) {
      return trace;
    }
    return new TraceContextDto(
        UUID.randomUUID().toString().replace("-", ""), TraceConstant.DEFAULT_STEP);
  }

  /**
   * 校验请求使用的 MCP 协议版本是否与网关统一版本一致。
   *
   * @param request 解析后的 JSON-RPC 请求
   * @param method JSON-RPC 方法名
   * @param protocolVersion 请求头 MCP-Protocol-Version
   */
  private void validateProtocolVersion(
      Map<String, Object> request, String method, String protocolVersion) {
    if ("initialize".equals(method)) {
      Object paramsValue = request.get("params");
      Map<String, Object> params = paramsValue instanceof Map<?, ?> map ? castMap(map) : null;
      Object version = params == null ? null : params.get("protocolVersion");
      if (!McpProtocolConstant.VERSION.equals(version)) {
        throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "不支持的 MCP 协议版本");
      }
      return;
    }
    if (!McpProtocolConstant.VERSION.equals(protocolVersion)) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "不支持的 MCP 协议版本");
    }
  }

  /**
   * 将通配符映射转换为字符串键映射。
   *
   * @param map 原始映射
   * @return 转换后的映射
   */
  @SuppressWarnings("unchecked")
  private Map<String, Object> castMap(Map<?, ?> map) {
    return (Map<String, Object>) map;
  }

  /**
   * 解析代码生成的 llm_chat 工具描述符 JSON。
   *
   * @return 工具描述符映射
   */
  private Map<String, Object> descriptor() {
    Map<String, Object> descriptor = parseObject(ToolCatalogGen.LLM_CHAT_DESCRIPTOR_JSON);
    // 生成描述符异常缺失时视为服务内部错误
    if (descriptor == null) {
      throw new PlatformException(ErrorCode.INTERNAL, "LLM 工具描述符缺失");
    }
    return descriptor;
  }

  /**
   * 构造 tools/call 的未实现错误结果。
   *
   * @param traceId 当前请求追踪标识
   * @return MCP 工具结果映射，content 首项为 NOT_IMPLEMENTED 错误 JSON 文本，isError 为 true
   */
  private Map<String, Object> toolErrorResult(String traceId) {
    ErrorDto dto =
        new ErrorDto(
            ErrorCode.NOT_IMPLEMENTED.getCode(),
            "llm_chat is not implemented",
            traceId,
            ErrorCode.NOT_IMPLEMENTED.isRetryable(),
            null);
    Map<String, Object> contentItem = new LinkedHashMap<>();
    contentItem.put("type", "text");
    contentItem.put("text", writeJson(dto));
    Map<String, Object> result = new LinkedHashMap<>();
    result.put("content", List.of(contentItem));
    result.put("isError", true);
    return result;
  }

  /**
   * 构造 JSON-RPC 成功响应。
   *
   * @param id 请求中的 id 字段，可为 null
   * @param result 响应 result 内容
   * @return 200 JSON 响应实体
   */
  private ResponseEntity<String> jsonResponse(Object id, Object result) {
    Map<String, Object> response = new LinkedHashMap<>();
    response.put("jsonrpc", "2.0");
    response.put("id", id);
    response.put("result", result);
    return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(writeJson(response));
  }

  /**
   * 构造 JSON-RPC 错误响应。
   *
   * @param id 请求中的 id 字段，可为 null
   * @param code JSON-RPC 错误码
   * @param message JSON-RPC 错误消息
   * @param errorCode 平台错误码，用于填充 error.data
   * @param traceId 当前请求追踪标识
   * @return 200 JSON 响应实体
   */
  private ResponseEntity<String> jsonRpcError(
      Object id, int code, String message, ErrorCode errorCode, String traceId) {
    ErrorDto dto =
        new ErrorDto(errorCode.getCode(), message, traceId, errorCode.isRetryable(), null);
    Map<String, Object> error = new LinkedHashMap<>();
    error.put("code", code);
    error.put("message", message);
    error.put("data", dto);
    Map<String, Object> response = new LinkedHashMap<>();
    response.put("jsonrpc", "2.0");
    response.put("id", id);
    response.put("error", error);
    return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(writeJson(response));
  }

  /**
   * 将请求体解析为 JSON 对象。
   *
   * @param body 原始请求体
   * @return 解析得到的 Map；非对象或解析失败时返回 null
   */
  @SuppressWarnings("unchecked")
  private Map<String, Object> parseObject(String body) {
    // 空值或以非对象起始符开头的文本直接判定为非 JSON 对象
    if (body == null || !body.strip().startsWith("{")) {
      return null;
    }
    try {
      Object parsed = objectMapper.readValue(body, Map.class);
      return parsed instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    } catch (Exception exception) {
      return null;
    }
  }

  /**
   * 将对象序列化为 JSON 字符串。
   *
   * @param value 待序列化对象
   * @return JSON 字符串
   */
  private String writeJson(Object value) {
    try {
      return objectMapper.writeValueAsString(value);
    } catch (Exception exception) {
      throw new PlatformException(ErrorCode.INTERNAL, "响应序列化失败");
    }
  }
}
