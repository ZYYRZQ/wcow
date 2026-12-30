package com.wcow.platform.gateway.error;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.ErrorDto;
import com.wcow.platform.common.error.PlatformException;
import io.netty.handler.timeout.ReadTimeoutException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * MCP 上游错误归一化组件。
 *
 * <p>将上游 MCP 服务返回的工具错误、JSON-RPC 错误以及调用异常统一转换为平台约定的 {@link ErrorDto} 结构，保证对下游调用方暴露一致的错误格式。
 */
@Component
public class McpErrorNormalizer {

  /** 全局 Jackson ObjectMapper，用于 JSON 解析与序列化。 */
  private final ObjectMapper objectMapper;

  /**
   * 构造错误归一化组件。
   *
   * @param objectMapper 全局 Jackson ObjectMapper
   */
  public McpErrorNormalizer(ObjectMapper objectMapper) {
    this.objectMapper = objectMapper;
  }

  /**
   * 归一化 MCP tools/call 的 JSON-RPC 响应。
   *
   * <p>仅当响应中 result.isError 为 true 且 content 首项文本不是平台统一错误结构时， 才将首项文本替换为 UPSTREAM_ERROR 结构的 JSON
   * 字符串；其余情况原样返回。
   *
   * @param service 上游服务名称，写入错误详情
   * @param body 上游返回的原始响应体
   * @param traceId 当前请求追踪标识
   * @return 归一化后的响应体；无法解析或不满足条件时返回原始 body
   */
  public String normalizeToolResult(String service, String body, String traceId) {
    Map<String, Object> root = parseObject(body);
    // 响应体不是合法 JSON 对象时直接透传
    if (root == null) {
      return body;
    }
    Object result = root.get("result");
    // 缺少 result 对象或类型不符时直接透传
    if (!(result instanceof Map<?, ?> resultMap)) {
      return body;
    }
    // 非错误结果无需改写
    if (!Boolean.TRUE.equals(resultMap.get("isError"))) {
      return body;
    }
    Object content = resultMap.get("content");
    // content 为空或首项不是对象时直接透传
    if (!(content instanceof List<?> contentList) || contentList.isEmpty()) {
      return body;
    }
    Object first = contentList.get(0);
    if (!(first instanceof Map<?, ?> firstMap)) {
      return body;
    }
    Object text = firstMap.get("text");
    // 文本已是平台统一错误结构时保持原样
    if (text instanceof String textValue && isUnifiedError(textValue)) {
      return body;
    }
    try {
      @SuppressWarnings("unchecked")
      Map<String, Object> mutableFirst = (Map<String, Object>) first;
      // 用 UPSTREAM_ERROR 结构的 JSON 文本替换原始错误文本
      mutableFirst.put(
          "text",
          objectMapper.writeValueAsString(
              toErrorMap(upstreamError(service, "上游工具返回错误", null, traceId))));
      return objectMapper.writeValueAsString(root);
    } catch (Exception exception) {
      // 序列化失败时兜底返回原始响应体
      return body;
    }
  }

  /**
   * 归一化 JSON-RPC error 响应。
   *
   * <p>当响应包含 error 对象时，根据 JSON-RPC 错误码映射为平台错误码， 并在 error.data 中写入统一错误结构。
   *
   * @param service 上游服务名称，写入错误详情
   * @param body 上游返回的原始响应体
   * @param traceId 当前请求追踪标识
   * @return 归一化后的响应体；非 JSON 对象或缺少 error 时返回原始 body
   */
  public String normalizeJsonRpcError(String service, String body, String traceId) {
    Map<String, Object> root = parseObject(body);
    // 响应体不是合法 JSON 对象时直接透传
    if (root == null) {
      return body;
    }
    Object errorObject = root.get("error");
    // 缺少 error 对象时无需归一化
    if (!(errorObject instanceof Map<?, ?> errorMap)) {
      return body;
    }
    // 读取 JSON-RPC 错误码，缺失或非数字时按 0 处理
    int rpcCode = errorMap.get("code") instanceof Number number ? number.intValue() : 0;
    // 读取 JSON-RPC 错误消息，缺失或非字符串时使用默认文案
    String message = errorMap.get("message") instanceof String text ? text : "上游 JSON-RPC 错误";
    // JSON-RPC 标准错误码到平台错误码的映射
    ErrorCode code =
        switch (rpcCode) {
          // 解析错误、非法请求、参数非法统一归为 INVALID_ARGUMENT
          case -32700, -32600, -32602 -> ErrorCode.INVALID_ARGUMENT;
          // 方法不存在归为 NOT_FOUND
          case -32601 -> ErrorCode.NOT_FOUND;
          // 内部错误归为 INTERNAL
          case -32603 -> ErrorCode.INTERNAL;
          // 其余未知错误码统一归为 UPSTREAM_ERROR
          default -> ErrorCode.UPSTREAM_ERROR;
        };
    ErrorDto dto =
        new ErrorDto(
            code.getCode(),
            message,
            traceId,
            code.isRetryable(),
            Map.of("service", service, "rpcCode", rpcCode));
    try {
      @SuppressWarnings("unchecked")
      Map<String, Object> mutableError = (Map<String, Object>) errorObject;
      mutableError.put("data", toErrorMap(dto));
      return objectMapper.writeValueAsString(root);
    } catch (Exception exception) {
      // 序列化失败时兜底返回原始响应体
      return body;
    }
  }

  /**
   * 将调用上游过程中抛出的异常转换为统一错误载体。
   *
   * @param service 上游服务名称，写入错误详情
   * @param error 捕获到的异常
   * @param traceId 当前请求追踪标识
   * @return 平台业务异常保留原错误码；超时异常映射为 TIMEOUT；其余映射为 UPSTREAM_ERROR
   */
  public ErrorDto fromException(String service, Throwable error, String traceId) {
    // 平台业务异常直接沿用其错误码、消息与详情
    if (error instanceof PlatformException platformException) {
      ErrorCode code = platformException.getCode();
      return new ErrorDto(
          code.getCode(),
          platformException.getMessage(),
          traceId,
          code.isRetryable(),
          platformException.getDetails());
    }
    // 超时类异常统一映射为可重试的 TIMEOUT
    if (isTimeout(error)) {
      return new ErrorDto(
          ErrorCode.TIMEOUT.getCode(), "上游请求超时", traceId, true, Map.of("service", service));
    }
    // 其余异常统一映射为 UPSTREAM_ERROR
    return upstreamError(service, "上游服务不可用", null, traceId);
  }

  /**
   * 根据上游 HTTP 状态码构造统一错误载体。
   *
   * @param service 上游服务名称
   * @param status 上游返回的 HTTP 状态码，写入详情 upstreamStatus
   * @param body 上游响应体，当前不解析
   * @param traceId 当前请求追踪标识
   * @return UPSTREAM_ERROR 错误载体
   */
  public ErrorDto fromUpstreamStatus(String service, int status, String body, String traceId) {
    return upstreamError(service, "上游服务返回错误: " + status, status, traceId);
  }

  /**
   * 构造 UPSTREAM_ERROR 错误载体。
   *
   * @param service 上游服务名称
   * @param message 错误消息
   * @param upstreamStatus 上游 HTTP 状态码，为 null 时不写入详情
   * @param traceId 当前请求追踪标识
   * @return 带服务与可选状态码详情的错误载体
   */
  public ErrorDto upstreamError(
      String service, String message, Integer upstreamStatus, String traceId) {
    Map<String, Object> details = new LinkedHashMap<>();
    details.put("service", service);
    if (upstreamStatus != null) {
      details.put("upstreamStatus", upstreamStatus);
    }
    return new ErrorDto(
        ErrorCode.UPSTREAM_ERROR.getCode(),
        message,
        traceId,
        ErrorCode.UPSTREAM_ERROR.isRetryable(),
        details);
  }

  /**
   * 判断异常或其 cause 链中是否包含超时类异常。
   *
   * @param error 待判断的异常
   * @return true 表示属于超时异常
   */
  private boolean isTimeout(Throwable error) {
    Throwable current = error;
    while (current != null) {
      // 命中 Netty 读超时、JDK TimeoutException 或类名包含 Timeout 的异常均视为超时
      if (current instanceof ReadTimeoutException
          || current instanceof TimeoutException
          || current.getClass().getName().contains("Timeout")) {
        return true;
      }
      current = current.getCause();
    }
    return false;
  }

  /**
   * 判断给定文本是否为平台统一错误结构的 JSON。
   *
   * @param text 待判断的文本
   * @return true 表示具备已知错误码、message、traceId 与 retryable 字段
   */
  private boolean isUnifiedError(String text) {
    Map<String, Object> candidate = parseObject(text);
    if (candidate == null) {
      return false;
    }
    Object code = candidate.get("code");
    // 错误码必须为字符串且属于已知错误码集合
    if (!(code instanceof String codeValue) || !isKnownCode(codeValue)) {
      return false;
    }
    return candidate.get("message") instanceof String
        && candidate.get("traceId") instanceof String
        && candidate.get("retryable") instanceof Boolean;
  }

  /**
   * 判断错误码字符串是否属于 {@link ErrorCode} 已定义的值。
   *
   * @param code 错误码字符串
   * @return true 表示已知错误码
   */
  private boolean isKnownCode(String code) {
    for (ErrorCode value : ErrorCode.values()) {
      if (value.getCode().equals(code)) {
        return true;
      }
    }
    return false;
  }

  /**
   * 将响应体解析为 JSON 对象。
   *
   * @param body 原始响应体
   * @return 解析得到的可变 Map；非对象或解析失败时返回 null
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
   * 将 {@link ErrorDto} 转换为有序字段映射，用于写入上游响应。
   *
   * @param dto 错误载体
   * @return 包含 code、message、traceId、retryable、details 的有序映射
   */
  private Map<String, Object> toErrorMap(ErrorDto dto) {
    Map<String, Object> map = new LinkedHashMap<>();
    map.put("code", dto.code());
    map.put("message", dto.message());
    map.put("traceId", dto.traceId());
    map.put("retryable", dto.retryable());
    map.put("details", dto.details());
    return map;
  }
}
