package com.wcow.platform.feature.auth;

import com.wcow.platform.feature.auth.dto.SessionCreateDto;
import com.wcow.platform.feature.auth.dto.SessionDto;
import com.wcow.platform.feature.auth.dto.SessionRefreshDto;
import com.wcow.platform.feature.auth.dto.TokenPairDto;
import com.wcow.platform.feature.user.api.IUserService;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 会话认证控制器。
 *
 * <p>提供登录、刷新与登出三个端点：登录与刷新免鉴权，登出需携带有效 access 令牌； 控制器只负责参数接收、阻塞调用包装与响应组装，业务逻辑在 {@link SessionService}
 * 与 {@link IUserService}。
 */
@RestController
@RequestMapping("/api/v1/sessions")
public class SessionController {

  /** 令牌前缀配置。 */
  private final JwtProperties jwtProperties;

  /** 会话服务。 */
  private final SessionService sessionService;

  /** 用户服务接口，用于登录时校验邮箱与密码。 */
  private final IUserService userService;

  /**
   * 构造会话控制器。
   *
   * @param jwtProperties JWT 配置属性
   * @param sessionService 会话服务
   * @param userService 用户服务接口
   */
  public SessionController(
      JwtProperties jwtProperties, SessionService sessionService, IUserService userService) {
    this.jwtProperties = jwtProperties;
    this.sessionService = sessionService;
    this.userService = userService;
  }

  /**
   * 登录并创建新会话。
   *
   * @param request 登录请求体
   * @return 201 与新会话令牌
   */
  @PostMapping
  public Mono<ResponseEntity<SessionDto>> create(@Valid @RequestBody SessionCreateDto request) {
    return Mono.fromCallable(() -> userService.authenticate(request.email(), request.password()))
        .subscribeOn(Schedulers.boundedElastic())
        .flatMap(sessionService::generate)
        .map(pair ->
            ResponseEntity.created(URI.create("/api/v1/sessions/current")).body(toDto(pair)));
  }

  /**
   * 使用 refresh 令牌刷新当前会话。
   *
   * @param request 刷新请求体
   * @return 200 与新会话令牌
   */
  @PatchMapping(value = "/current", consumes = "application/merge-patch+json")
  public Mono<ResponseEntity<SessionDto>> refresh(@Valid @RequestBody SessionRefreshDto request) {
    return sessionService
        .refresh(request.refreshToken())
        .map(pair -> ResponseEntity.ok(toDto(pair)));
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
    return sessionService
        .logout(null, accessToken)
        .then(Mono.just(ResponseEntity.noContent().build()));
  }

  /**
   * 将内部令牌对转换为对外会话载体。
   *
   * @param pair 令牌对
   * @return 会话响应载体
   */
  private static SessionDto toDto(TokenPairDto pair) {
    String id = UUID.randomUUID().toString().replace("-", "");
    return new SessionDto(id, pair.accessToken(), pair.refreshToken(), pair.expiresAt());
  }
}
