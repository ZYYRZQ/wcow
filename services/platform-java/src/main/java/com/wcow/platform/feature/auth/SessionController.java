package com.wcow.platform.feature.auth;

import com.wcow.platform.common.serialization.JsonSerializer;
import com.wcow.platform.common.trace.TraceConstant;
import com.wcow.platform.common.trace.TraceContextDto;
import com.wcow.platform.common.util.RespUtil;
import com.wcow.platform.feature.audit.api.IAuditLogService;
import com.wcow.platform.feature.auth.dto.SessionCreateDto;
import com.wcow.platform.feature.auth.dto.SessionDto;
import com.wcow.platform.feature.auth.dto.SessionRefreshDto;
import com.wcow.platform.feature.auth.dto.TokenPairDto;
import com.wcow.platform.feature.user.api.IUserService;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * 会话认证控制器。
 *
 * <p>提供登录、刷新与登出三个端点：登录与刷新免鉴权，登出需携带有效 access 令牌； 登录成功向审计缓冲写入 auth.login 事件，控制器只负责参数接收、阻塞调用包装与响应组装。
 */
@RestController
@RequestMapping("/sessions")
public class SessionController {

  /** 令牌前缀配置。 */
  private final JwtProperties jwtProperties;

  /** 会话服务。 */
  private final SessionService sessionService;

  /** 用户服务接口，用于登录时校验邮箱与密码。 */
  private final IUserService userService;

  /** 审计日志服务接口。 */
  private final IAuditLogService auditLogService;

  /** JSON 序列化门面。 */
  private final JsonSerializer jsonSerializer;

  /**
   * 构造会话控制器。
   *
   * @param jwtProperties JWT 配置属性
   * @param sessionService 会话服务
   * @param userService 用户服务接口
   * @param auditLogService 审计日志服务接口
   * @param jsonSerializer JSON 序列化门面
   */
  public SessionController(
      JwtProperties jwtProperties,
      SessionService sessionService,
      IUserService userService,
      IAuditLogService auditLogService,
      JsonSerializer jsonSerializer) {
    this.jwtProperties = jwtProperties;
    this.sessionService = sessionService;
    this.userService = userService;
    this.auditLogService = auditLogService;
    this.jsonSerializer = jsonSerializer;
  }

  /**
   * 登录并创建新会话。
   *
   * @param request 登录请求体
   * @param exchange 当前请求响应交换对象
   * @return 201 与 Location 响应头及新会话令牌
   */
  @PostMapping
  public Mono<ResponseEntity<SessionDto>> create(
      @Valid @RequestBody SessionCreateDto request, ServerWebExchange exchange) {
    String traceId = resolveTraceId(exchange);
    String normalizedEmail = request.email().strip().toLowerCase(Locale.ROOT);
    return RespUtil.createdWithBody(
        RespUtil.call(
                () -> {
                  long userId = userService.authenticate(request.email(), request.password());
                  String detail =
                      jsonSerializer.serializeToString(Map.of("email", normalizedEmail));
                  auditLogService.record(userId, "auth.login", 0, detail, traceId);
                  return userId;
                })
            .flatMap(sessionService::generate)
            .map(SessionController::toDto),
        pair -> URI.create("/api/sessions/current"));
  }

  /**
   * 使用 refresh 令牌刷新当前会话。
   *
   * @param request 刷新请求体
   * @return 200 与新会话令牌
   */
  @PatchMapping(value = "/current", consumes = "application/merge-patch+json")
  public Mono<ResponseEntity<SessionDto>> refresh(@Valid @RequestBody SessionRefreshDto request) {
    return RespUtil.ok(
        sessionService.refresh(request.refreshToken()).map(SessionController::toDto));
  }

  /**
   * 登出当前会话。
   *
   * @param authorization Authorization 请求头
   * @return 204 空响应
   */
  @DeleteMapping("/current")
  public Mono<ResponseEntity<Void>> delete(
      @RequestHeader(value = "Authorization", required = false) String authorization) {
    String accessToken = AuthPaths.extractToken(authorization, jwtProperties.getPrefix());
    return RespUtil.noContent(sessionService.logout(null, accessToken));
  }

  /**
   * 读取请求追踪 id，缺失时生成去连字符 32 位 UUID 兜底。
   *
   * @param exchange 当前请求响应交换对象
   * @return 32 位追踪 id
   */
  private static String resolveTraceId(ServerWebExchange exchange) {
    TraceContextDto trace = exchange.getAttribute(TraceConstant.TRACE_CONTEXT_ATTRIBUTE);
    return trace != null ? trace.traceId() : UUID.randomUUID().toString().replace("-", "");
  }

  /**
   * 将内部令牌对转换为对外会话载体。
   *
   * @param pair 令牌对
   * @return 会话响应载体
   */
  private static SessionDto toDto(TokenPairDto pair) {
    return new SessionDto(pair.accessToken(), pair.refreshToken());
  }
}
