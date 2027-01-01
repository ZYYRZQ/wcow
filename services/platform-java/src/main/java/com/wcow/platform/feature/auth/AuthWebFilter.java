package com.wcow.platform.feature.auth;

import com.wcow.platform.common.context.SubjectContext;
import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.ErrorMessageDto;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.common.trace.TraceConstant;
import com.wcow.platform.common.trace.TraceContextDto;
import com.wcow.platform.logging.TraceContextLog;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

/**
 * 请求鉴权过滤器。
 *
 * <p>位于 {@code TraceContextWebFilter} 之后，保证错误响应可以读取已写入的 traceId； 白名单请求直接放行，携带 Authorization
 * 时尝试仅校验签名解析身份，失败只记 DEBUG 日志不阻断。 受保护请求校验 Authorization 中的 access 令牌与会话版本号，通过后把用户 id 写入 {@link
 * SubjectContext}。
 *
 * <p>状态码语义固定：缺少令牌或令牌解析失败返回 401「未登录」； 令牌解析成功但 JWT 过期或会话版本失效返回 403「登录过期」； 其他异常与 Redis 异常统一返回
 * 500「服务内部错误」。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class AuthWebFilter implements WebFilter {

  /** 日志器。 */
  private static final Logger log = LoggerFactory.getLogger(AuthWebFilter.class);

  /** Authorization 请求头名称。 */
  private static final String AUTHORIZATION = "Authorization";

  /** 会话服务。 */
  private final SessionService sessionService;

  /** JWT 工具，用于白名单请求的可选身份解析。 */
  private final JwtUtil jwtUtil;

  /** JWT 配置属性。 */
  private final JwtProperties jwtProperties;

  /** 全局 ObjectMapper，用于序列化错误响应体。 */
  private final ObjectMapper objectMapper;

  /**
   * 构造鉴权过滤器。
   *
   * @param sessionService 会话服务
   * @param jwtUtil JWT 工具
   * @param jwtProperties JWT 配置属性
   * @param objectMapper 全局 ObjectMapper
   */
  public AuthWebFilter(
      SessionService sessionService,
      JwtUtil jwtUtil,
      JwtProperties jwtProperties,
      ObjectMapper objectMapper) {
    this.sessionService = sessionService;
    this.jwtUtil = jwtUtil;
    this.jwtProperties = jwtProperties;
    this.objectMapper = objectMapper;
  }

  /**
   * 执行鉴权过滤。
   *
   * @param exchange 当前请求响应交换对象
   * @param chain 过滤器链
   * @return 下游处理完成信号
   */
  @Override
  public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
    HttpMethod method = exchange.getRequest().getMethod();
    String path = exchange.getRequest().getPath().pathWithinApplication().value();
    String authorization = exchange.getRequest().getHeaders().getFirst(AUTHORIZATION);
    if (AuthPaths.isWhitelisted(method, path)) {
      tryParseIdentity(exchange, authorization, path);
      return chain.filter(exchange);
    }
    String token = AuthPaths.extractToken(authorization, jwtProperties.getPrefix());
    if (!StringUtils.hasText(token)) {
      return writeError(exchange, ErrorCode.UNAUTHENTICATED, "未登录", null);
    }
    // 错误处理只包裹令牌校验阶段，不拦截下游控制器抛出的业务异常
    return sessionService
        .auth(token)
        .onErrorResume(error -> handleAuthError(exchange, error))
        .flatMap(
            userId -> {
              SubjectContext.setSubject(exchange, userId);
              return chain.filter(exchange);
            });
  }

  /**
   * 处理令牌校验阶段异常并写入错误响应。
   *
   * @param exchange 当前请求响应交换对象
   * @param error 校验异常
   * @return 写响应完成后返回空 Mono，终止后续调用链
   */
  private Mono<Long> handleAuthError(ServerWebExchange exchange, Throwable error) {
    if (error instanceof PlatformException platformException) {
      ErrorCode code = platformException.getCode();
      // 仅透传会话校验的 401 未登录与 403 登录过期，其余平台异常统一按 500 处理
      if (code == ErrorCode.UNAUTHENTICATED || code == ErrorCode.LOGIN_EXPIRED) {
        return writeError(exchange, code, platformException.getMessage(), platformException)
            .then(Mono.empty());
      }
      TraceContextLog.error(log, resolveTrace(exchange), "鉴权服务异常", platformException);
      return writeError(exchange, ErrorCode.INTERNAL, "服务内部错误", platformException)
          .then(Mono.empty());
    }
    TraceContextLog.error(log, resolveTrace(exchange), "鉴权失败", error);
    return writeError(exchange, ErrorCode.INTERNAL, "服务内部错误", error).then(Mono.empty());
  }

  /**
   * 白名单请求尝试解析令牌身份，失败仅记 DEBUG 日志。
   *
   * @param exchange 当前请求响应交换对象
   * @param authorization Authorization 请求头
   * @param path 请求路径
   */
  private void tryParseIdentity(ServerWebExchange exchange, String authorization, String path) {
    if (!StringUtils.hasText(authorization)) {
      return;
    }
    try {
      String token = AuthPaths.extractToken(authorization, jwtProperties.getPrefix());
      JwtUtil.Payload payload =
          jwtUtil.decodeIgnoringExpiration(token, jwtProperties.getAccess().getSecret());
      SubjectContext.setSubject(exchange, Long.parseLong(payload.sub()));
    } catch (RuntimeException exception) {
      log.debug("免登录接口解析令牌身份失败 path={} reason={}", path, exception.getMessage());
    }
  }

  /**
   * 写入统一错误响应。
   *
   * @param exchange 当前请求响应交换对象
   * @param code 错误码
   * @param message 错误消息
   * @param error 触发异常，可为 null
   * @return 写响应完成信号
   */
  private Mono<Void> writeError(
      ServerWebExchange exchange, ErrorCode code, String message, Throwable error) {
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
   * 从交换属性读取追踪上下文，缺失时兜底生成并写回。
   *
   * @param exchange 当前请求响应交换对象
   * @return 追踪上下文
   */
  private static TraceContextDto resolveTrace(ServerWebExchange exchange) {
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
}
