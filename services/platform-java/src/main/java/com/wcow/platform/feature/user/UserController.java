package com.wcow.platform.feature.user;

import com.wcow.platform.common.trace.TraceConstant;
import com.wcow.platform.common.trace.TraceContextDto;
import com.wcow.platform.common.util.RespUtil;
import com.wcow.platform.feature.user.dto.UserCreateDto;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * 用户控制器。
 *
 * <p>提供免登录注册端点，阻塞的 BCrypt 计算、验证码校验、数据库写入与邮件发送经 {@link RespUtil} 统一在 boundedElastic 线程执行。
 */
@RestController
@RequestMapping("/users")
public class UserController {

  /** 用户业务服务。 */
  private final UserService userService;

  /**
   * 构造用户控制器。
   *
   * @param userService 用户业务服务
   */
  public UserController(UserService userService) {
    this.userService = userService;
  }

  /**
   * 注册用户。
   *
   * @param request 注册请求体
   * @param exchange 当前请求响应交换对象
   * @return 201 与 Location 响应头，无响应体
   */
  @PostMapping
  public Mono<ResponseEntity<Void>> create(
      @Valid @RequestBody UserCreateDto request, ServerWebExchange exchange) {
    String traceId = resolveTraceId(exchange);
    return RespUtil.created(
        RespUtil.call(() -> userService.create(request, traceId)),
        user -> URI.create("/api/users/" + user.id()));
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
}
