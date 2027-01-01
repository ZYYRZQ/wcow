package com.wcow.platform.gateway.proxy;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.ErrorDto;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.common.trace.TraceConstant;
import com.wcow.platform.common.trace.TraceContextDto;
import com.wcow.platform.gateway.config.UpstreamProperties;
import com.wcow.platform.gateway.error.McpErrorNormalizer;
import com.wcow.platform.logging.TraceContextLog;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

/**
 * MCP 代理控制器。
 *
 * <p>暴露 /mcp/{service} POST 端点，将请求转发至配置的上游 MCP 服务。 对上游响应进行错误归一化与 SSE 载荷提取，并在转发异常或上游错误状态时返回统一错误结构。
 */
@RestController
public class McpProxyController {

  private static final Logger log = LoggerFactory.getLogger(McpProxyController.class);

  /** 上游转发客户端。 */
  private final McpProxyClient client;

  /** 上游错误归一化组件。 */
  private final McpErrorNormalizer normalizer;

  /** 上游服务配置属性。 */
  private final UpstreamProperties properties;

  /** 全局 Jackson ObjectMapper，用于解析 SSE 载荷与序列化错误响应。 */
  private final ObjectMapper objectMapper;

  /**
   * 构造 MCP 代理控制器。
   *
   * @param client 上游转发客户端
   * @param normalizer 上游错误归一化组件
   * @param properties 上游服务配置属性
   * @param objectMapper 全局 Jackson ObjectMapper
   */
  public McpProxyController(
      McpProxyClient client,
      McpErrorNormalizer normalizer,
      UpstreamProperties properties,
      ObjectMapper objectMapper) {
    this.client = client;
    this.normalizer = normalizer;
    this.properties = properties;
    this.objectMapper = objectMapper;
  }

  /**
   * 处理指定服务的 MCP 请求并代理转发到上游。
   *
   * @param service 路径中的上游服务名
   * @param body 原始请求体，可为空
   * @param sessionId 请求头 Mcp-Session-Id，可为空
   * @param accept 请求头 Accept，缺失时默认为 application/json 与 text/event-stream
   * @param protocolVersion 请求头 MCP-Protocol-Version，可为空
   * @param exchange 当前请求响应交换对象
   * @return 代理响应实体；服务未配置或转发失败时返回统一错误结构
   */
  @PostMapping("/mcp/{service}")
  public Mono<ResponseEntity<String>> proxy(
      @PathVariable String service,
      @RequestBody(required = false) String body,
      @RequestHeader(value = "Mcp-Session-Id", required = false) String sessionId,
      @RequestHeader(
              value = "Accept",
              required = false,
              defaultValue = "application/json, text/event-stream")
          String accept,
      @RequestHeader(value = McpProtocolConstant.HEADER, required = false) String protocolVersion,
      ServerWebExchange exchange) {
    TraceContextDto trace = resolveTrace(exchange);
    // 仅允许转发配置中存在的服务，避免任意 URL 访问
    if (!properties.upstreams().containsKey(service)) {
      return errorResponse(ErrorCode.NOT_FOUND, "未知 MCP 服务: " + service, trace);
    }
    String payload = body == null ? "" : body;
    // 校验请求使用的 MCP 协议版本，不匹配时直接拒绝且不调用上游
    try {
      validateProtocolVersion(payload, protocolVersion);
    } catch (PlatformException exception) {
      return errorResponse(exception.getCode(), exception.getMessage(), trace);
    }
    return client
        .forward(service, payload, sessionId, accept, protocolVersion, trace)
        .map(result -> toResponse(service, result, trace))
        // 转发过程中的异常统一转换为错误响应
        .onErrorResume(error -> toErrorResponse(service, error, trace));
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
   * 将转发过程中的异常转换为统一错误响应。
   *
   * @param service 上游服务名
   * @param error 转发过程中的异常
   * @param trace 当前请求追踪上下文
   * @return 包含统一错误载体的响应实体
   */
  private Mono<ResponseEntity<String>> toErrorResponse(
      String service, Throwable error, TraceContextDto trace) {
    ErrorDto dto = normalizer.fromException(service, error, trace.traceId());
    TraceContextLog.error(log, trace, "MCP proxy error service=" + service, error);
    return Mono.just(
        ResponseEntity.status(statusOf(dto))
            .contentType(MediaType.APPLICATION_JSON)
            .body(writeJson(dto)));
  }

  /**
   * 校验请求携带的 MCP 协议版本是否与网关统一版本一致。
   *
   * <p>initialize 请求校验请求体 params.protocolVersion；其余请求校验 MCP-Protocol-Version 请求头。 不匹配时抛出
   * INVALID_ARGUMENT 平台异常。
   *
   * @param body 原始请求体
   * @param protocolVersion 请求头 MCP-Protocol-Version
   */
  private void validateProtocolVersion(String body, String protocolVersion) {
    Map<String, Object> request = parseObject(body);
    if (request != null && "initialize".equals(request.get("method"))) {
      Map<String, Object> params = asMap(request.get("params"));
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
   * 将请求体解析为 JSON 对象。
   *
   * @param body 原始请求体
   * @return 解析得到的 Map；非对象或解析失败时返回 null
   */
  private Map<String, Object> parseObject(String body) {
    if (body == null || !body.strip().startsWith("{")) {
      return null;
    }
    try {
      return asMap(objectMapper.readValue(body, Object.class));
    } catch (Exception exception) {
      return null;
    }
  }

  /**
   * 将任意对象安全转换为字符串键映射。
   *
   * @param value 待转换对象
   * @return 转换后的 Map；不是 Map 时返回 null
   */
  @SuppressWarnings("unchecked")
  private Map<String, Object> asMap(Object value) {
    return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
  }

  /**
   * 将上游响应包装转换为网关响应实体。
   *
   * @param service 上游服务名
   * @param result 上游响应包装结果
   * @param trace 当前请求追踪上下文
   * @return 网关响应实体，包含透传的会话头与归一化后的响应体
   */
  private ResponseEntity<String> toResponse(
      String service, ProxyResult result, TraceContextDto trace) {
    HttpHeaders headers = new HttpHeaders();
    // 上游返回新会话标识时回传给客户端
    if (StringUtils.hasText(result.sessionId())) {
      headers.set("Mcp-Session-Id", result.sessionId());
    }
    String contentType =
        StringUtils.hasText(result.contentType())
            ? result.contentType()
            : MediaType.APPLICATION_JSON_VALUE;
    // 上游状态码 >= 400 时统一映射为 UPSTREAM_ERROR 错误响应
    if (result.status() >= 400) {
      ErrorDto dto =
          normalizer.fromUpstreamStatus(service, result.status(), result.body(), trace.traceId());
      TraceContextLog.error(
          log,
          trace,
          "upstream error service=" + service + " status=" + result.status(),
          new IllegalStateException("upstream status " + result.status()));
      headers.setContentType(MediaType.APPLICATION_JSON);
      return ResponseEntity.status(ErrorCode.UPSTREAM_ERROR.getHttpStatus())
          .headers(headers)
          .body(writeJson(dto));
    }
    // 上游返回 SSE 流时提取其中的 JSON 载荷后再归一化
    if (contentType.contains(MediaType.TEXT_EVENT_STREAM_VALUE)) {
      String payload = extractSsePayload(result.body());
      headers.setContentType(MediaType.APPLICATION_JSON);
      String normalized =
          normalizer.normalizeJsonRpcError(
              service,
              normalizer.normalizeToolResult(service, payload, trace.traceId()),
              trace.traceId());
      return ResponseEntity.status(result.status()).headers(headers).body(normalized);
    }
    // 普通 JSON 响应直接归一化后返回
    headers.setContentType(MediaType.APPLICATION_JSON);
    String normalized =
        normalizer.normalizeJsonRpcError(
            service,
            normalizer.normalizeToolResult(service, result.body(), trace.traceId()),
            trace.traceId());
    return ResponseEntity.status(result.status()).headers(headers).body(normalized);
  }

  /**
   * 从 SSE 文本中提取首条合法 JSON 的 data 行载荷。
   *
   * @param body SSE 响应体
   * @return 提取到的 JSON 字符串；无合法 data 行时返回去除首尾空白后的原始响应体
   */
  private String extractSsePayload(String body) {
    if (body == null || body.isBlank()) {
      return "";
    }
    for (String line : body.split("\\R")) {
      // 仅处理以 data: 开头的行
      if (!line.startsWith("data:")) {
        continue;
      }
      String candidate = line.substring(5).strip();
      if (candidate.isEmpty()) {
        continue;
      }
      try {
        // 校验 data 内容为合法 JSON，命中即返回
        objectMapper.readValue(candidate, Object.class);
        return candidate;
      } catch (Exception ignored) {
        // 非法 JSON 的 data 行跳过，继续检查后续行
        continue;
      }
    }
    return body.strip();
  }

  /**
   * 根据错误载体中的错误码解析 HTTP 状态码。
   *
   * @param dto 统一错误载体
   * @return 错误码对应的 HTTP 状态码；无法识别时返回 INTERNAL 对应的状态码
   */
  private int statusOf(ErrorDto dto) {
    try {
      return ErrorCode.valueOf(dto.code()).getHttpStatus();
    } catch (IllegalArgumentException exception) {
      return ErrorCode.INTERNAL.getHttpStatus();
    }
  }

  /**
   * 将统一错误载体序列化为 JSON 字符串。
   *
   * @param dto 统一错误载体
   * @return JSON 字符串；序列化失败时回退为手工拼接的 JSON 字符串
   */
  private String writeJson(ErrorDto dto) {
    try {
      return objectMapper.writeValueAsString(dto);
    } catch (Exception exception) {
      return "{\"code\":\""
          + dto.code()
          + "\",\"message\":\""
          + dto.message()
          + "\",\"traceId\":\""
          + dto.traceId()
          + "\",\"retryable\":"
          + dto.retryable()
          + "}";
    }
  }
}
