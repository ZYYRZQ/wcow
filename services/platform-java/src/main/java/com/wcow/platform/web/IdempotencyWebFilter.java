package com.wcow.platform.web;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.ErrorMessageDto;
import com.wcow.platform.common.trace.TraceConstant;
import com.wcow.platform.common.trace.TraceContextDto;
import com.wcow.platform.logging.TraceContextLog;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Pattern;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpRequestDecorator;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.http.server.reactive.ServerHttpResponseDecorator;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

/**
 * POST 幂等重放过滤器。
 *
 * <p>仅处理携带 {@code Idempotency-Key} 请求头的 POST 请求；key 长度 1 到 64 且仅允许 {@code
 * [A-Za-z0-9_-]}。首次请求读取请求体并计算 SHA-256 哈希，执行后把响应状态码、Location、内容类型与响应体以 JSON 形式缓存到 {@code
 * wcow:idem:{key}}（TTL 24 小时）；同 key 且请求体哈希一致时按首次结果重放并追加 {@code Idempotency-Replayed: true} 响应头，同
 * key 不同请求体返回 422，5xx 不缓存。
 *
 * <p>过滤器位于鉴权过滤器之前，只依赖 Spring 与 common 包。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public class IdempotencyWebFilter implements WebFilter {

  /** 日志器。 */
  private static final Logger log = LoggerFactory.getLogger(IdempotencyWebFilter.class);

  /** 幂等键请求头名称。 */
  private static final String HEADER_IDEMPOTENCY_KEY = "Idempotency-Key";

  /** 重放响应标记头名称。 */
  private static final String HEADER_REPLAYED = "Idempotency-Replayed";

  /** 幂等键合法格式：1 到 64 位字母、数字、下划线或连字符。 */
  private static final Pattern KEY_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

  /** 幂等缓存 key 前缀。 */
  private static final String IDEM_PREFIX = "wcow:idem:";

  /** 幂等缓存有效期，24 小时。 */
  private static final Duration IDEM_TTL = Duration.ofHours(24);

  /** Redis 字符串操作模板。 */
  private final StringRedisTemplate redisTemplate;

  /** 全局 ObjectMapper。 */
  private final ObjectMapper objectMapper;

  /**
   * 构造幂等过滤器。
   *
   * @param redisTemplate Redis 字符串操作模板
   * @param objectMapper 全局 ObjectMapper
   */
  public IdempotencyWebFilter(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
    this.redisTemplate = redisTemplate;
    this.objectMapper = objectMapper;
  }

  /**
   * 执行幂等重放过滤。
   *
   * @param exchange 当前请求响应交换对象
   * @param chain 过滤器链
   * @return 处理完成信号
   */
  @Override
  public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
    if (exchange.getRequest().getMethod() != HttpMethod.POST) {
      return chain.filter(exchange);
    }
    String key = exchange.getRequest().getHeaders().getFirst(HEADER_IDEMPOTENCY_KEY);
    if (key == null) {
      return chain.filter(exchange);
    }
    if (!KEY_PATTERN.matcher(key).matches()) {
      return writeError(exchange, ErrorCode.INVALID_ARGUMENT, "Idempotency-Key 非法");
    }
    String redisKey = IDEM_PREFIX + key;
    // 先完整读取请求体用于计算哈希，再通过请求装饰器把相同字节回放给下游控制器
    return DataBufferUtils.join(exchange.getRequest().getBody())
        .map(
            buffer -> {
              byte[] bytes = new byte[buffer.readableByteCount()];
              buffer.read(bytes);
              DataBufferUtils.release(buffer);
              return bytes;
            })
        .defaultIfEmpty(new byte[0])
        .flatMap(requestBody -> handleRequest(exchange, chain, redisKey, requestBody));
  }

  /**
   * 处理已读取请求体的幂等请求，完成缓存比对、重放或下游执行。
   *
   * @param exchange 当前请求响应交换对象
   * @param chain 过滤器链
   * @param redisKey 幂等缓存 key
   * @param requestBody 请求体字节
   * @return 处理完成信号
   */
  private Mono<Void> handleRequest(
      ServerWebExchange exchange, WebFilterChain chain, String redisKey, byte[] requestBody) {
    String requestHash = sha256Hex(requestBody);
    String cached;
    try {
      cached = redisTemplate.opsForValue().get(redisKey);
    } catch (RuntimeException exception) {
      TraceContextLog.error(log, resolveTrace(exchange), "读取幂等缓存失败", exception);
      return writeError(exchange, ErrorCode.INTERNAL, "服务内部错误");
    }
    if (StringUtils.hasText(cached)) {
      try {
        IdemCache cache = objectMapper.readValue(cached, IdemCache.class);
        if (StringUtils.hasText(cache.requestHash()) && !cache.requestHash().equals(requestHash)) {
          return writeError(exchange, ErrorCode.IDEMPOTENCY_CONFLICT, "幂等键已用于不同请求体");
        }
        return replay(exchange, cache);
      } catch (RuntimeException exception) {
        // 缓存内容损坏时记录错误并按首次请求继续处理，避免请求永久失败
        TraceContextLog.error(log, resolveTrace(exchange), "解析幂等缓存失败", exception);
      }
    }
    ServerHttpRequest decoratedRequest = decorateRequest(exchange, requestBody);
    ServerWebExchange mutated = exchange.mutate().request(decoratedRequest).build();
    ServerHttpResponseDecorator decorator =
        new ServerHttpResponseDecorator(mutated.getResponse()) {
          @Override
          public Mono<Void> writeWith(Publisher<? extends DataBuffer> body) {
            return DataBufferUtils.join(Flux.from(body))
                .map(
                    buffer -> {
                      byte[] bytes = new byte[buffer.readableByteCount()];
                      buffer.read(bytes);
                      DataBufferUtils.release(buffer);
                      return bytes;
                    })
                .defaultIfEmpty(new byte[0])
                .flatMap(
                    bytes -> {
                      saveCache(mutated, redisKey, requestHash, getDelegate(), bytes);
                      if (bytes.length == 0) {
                        return Mono.empty();
                      }
                      DataBuffer wrapped = getDelegate().bufferFactory().wrap(bytes);
                      return getDelegate().writeWith(Mono.just(wrapped));
                    });
          }

          @Override
          public Mono<Void> setComplete() {
            saveCache(mutated, redisKey, requestHash, getDelegate(), new byte[0]);
            return getDelegate().setComplete();
          }
        };
    return chain.filter(mutated.mutate().response(decorator).build());
  }

  /**
   * 用缓存的请求体字节构造可重复读取的请求装饰器。
   *
   * @param exchange 当前请求响应交换对象
   * @param requestBody 请求体字节
   * @return 请求装饰器
   */
  private static ServerHttpRequest decorateRequest(ServerWebExchange exchange, byte[] requestBody) {
    return new ServerHttpRequestDecorator(exchange.getRequest()) {
      @Override
      public Flux<DataBuffer> getBody() {
        return Flux.defer(
            () -> Flux.just(exchange.getResponse().bufferFactory().wrap(requestBody)));
      }
    };
  }

  /**
   * 将首次响应写入 Redis 幂等缓存，写失败仅记 ERROR 日志不影响本次响应。
   *
   * @param exchange 当前请求响应交换对象
   * @param redisKey 缓存 key
   * @param requestHash 请求体 SHA-256 哈希
   * @param response 原始响应对象
   * @param bytes 响应体字节
   */
  private void saveCache(
      ServerWebExchange exchange,
      String redisKey,
      String requestHash,
      ServerHttpResponse response,
      byte[] bytes) {
    HttpStatusCode statusCode = response.getStatusCode();
    int status = statusCode == null ? HttpStatus.OK.value() : statusCode.value();
    // 5xx 属于服务端失败不缓存，允许调用方重试；2xx 与 4xx 按首次结果原样重放
    if (status >= 500) {
      return;
    }
    String location = response.getHeaders().getFirst(HttpHeaders.LOCATION);
    String contentType = response.getHeaders().getFirst(HttpHeaders.CONTENT_TYPE);
    String body = new String(bytes, StandardCharsets.UTF_8);
    try {
      IdemCache cache = new IdemCache(status, location, body, requestHash, contentType);
      redisTemplate.opsForValue().set(redisKey, objectMapper.writeValueAsString(cache), IDEM_TTL);
    } catch (RuntimeException exception) {
      TraceContextLog.error(log, resolveTrace(exchange), "写入幂等缓存失败", exception);
    }
  }

  /**
   * 按缓存内容重放首次响应。
   *
   * @param exchange 当前请求响应交换对象
   * @param cache 缓存的响应快照
   * @return 写响应完成信号
   */
  private Mono<Void> replay(ServerWebExchange exchange, IdemCache cache) {
    ServerHttpResponse response = exchange.getResponse();
    response.setStatusCode(HttpStatusCode.valueOf(cache.status()));
    response.getHeaders().set(HEADER_REPLAYED, "true");
    if (StringUtils.hasText(cache.location())) {
      response.getHeaders().set(HttpHeaders.LOCATION, cache.location());
    }
    if (!StringUtils.hasText(cache.body())) {
      return response.setComplete();
    }
    if (StringUtils.hasText(cache.contentType())) {
      response.getHeaders().setContentType(MediaType.parseMediaType(cache.contentType()));
    } else {
      response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
    }
    byte[] bytes = cache.body().getBytes(StandardCharsets.UTF_8);
    return response.writeWith(Mono.just(response.bufferFactory().wrap(bytes)));
  }

  /**
   * 写入统一错误响应。
   *
   * @param exchange 当前请求响应交换对象
   * @param code 错误码
   * @param message 错误消息
   * @return 写响应完成信号
   */
  private Mono<Void> writeError(ServerWebExchange exchange, ErrorCode code, String message) {
    TraceContextDto trace = resolveTrace(exchange);
    ErrorMessageDto body = new ErrorMessageDto(message);
    byte[] bytes;
    try {
      bytes = objectMapper.writeValueAsBytes(body);
    } catch (RuntimeException exception) {
      TraceContextLog.error(log, trace, "错误响应序列化失败", exception);
      bytes = "{}".getBytes(StandardCharsets.UTF_8);
    }
    ServerHttpResponse response = exchange.getResponse();
    response.setStatusCode(HttpStatus.valueOf(code.getHttpStatus()));
    response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
    return response.writeWith(Mono.just(response.bufferFactory().wrap(bytes)));
  }

  /**
   * 计算请求体字节的 SHA-256 十六进制摘要。
   *
   * @param bytes 请求体字节
   * @return 64 位小写十六进制哈希
   */
  private static String sha256Hex(byte[] bytes) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(bytes));
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("JDK 缺少 SHA-256 算法", exception);
    }
  }

  /**
   * 从交换属性读取追踪上下文，缺失时兜底生成并写回。
   *
   * @param exchange 当前请求响应交换对象，可为 null
   * @return 追踪上下文
   */
  private static TraceContextDto resolveTrace(ServerWebExchange exchange) {
    if (exchange != null) {
      TraceContextDto trace = exchange.getAttribute(TraceConstant.TRACE_CONTEXT_ATTRIBUTE);
      if (trace != null) {
        return trace;
      }
      TraceContextDto fallback =
          new TraceContextDto(
              UUID.randomUUID().toString().replace("-", ""), TraceConstant.DEFAULT_STEP);
      exchange.getAttributes().put(TraceConstant.TRACE_CONTEXT_ATTRIBUTE, fallback);
      return fallback;
    }
    return new TraceContextDto(
        UUID.randomUUID().toString().replace("-", ""), TraceConstant.DEFAULT_STEP);
  }

  /**
   * 幂等缓存快照。
   *
   * @param status HTTP 状态码
   * @param location Location 响应头，可为 null
   * @param body 响应体原文，可为空
   * @param requestHash 首次请求体 SHA-256 哈希
   * @param contentType 响应内容类型，可为 null
   */
  public record IdemCache(
      int status, String location, String body, String requestHash, String contentType) {}
}
