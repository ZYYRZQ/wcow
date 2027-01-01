package com.wcow.platform.feature.auth;

import com.wcow.platform.common.context.SubjectContext;
import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.common.trace.TraceConstant;
import com.wcow.platform.common.trace.TraceContextDto;
import com.wcow.platform.common.util.RespUtil;
import com.wcow.platform.feature.auth.dto.PasswordChangeDto;
import com.wcow.platform.feature.auth.dto.PasswordResetCreateDto;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * 密码重置与修改控制器。
 *
 * <p>忘记密码端点免登录，修改密码端点需登录并从 {@link SubjectContext} 读取当前用户 id；两者成功均返回 204 空响应。
 */
@RestController
public class PasswordResetController {

  /** 密码重置服务。 */
  private final PasswordResetService passwordResetService;

  /**
   * 构造密码重置控制器。
   *
   * @param passwordResetService 密码重置服务
   */
  public PasswordResetController(PasswordResetService passwordResetService) {
    this.passwordResetService = passwordResetService;
  }

  /**
   * 忘记密码重置。
   *
   * @param request 重置请求体
   * @param exchange 当前请求响应交换对象
   * @return 204 空响应
   */
  @PostMapping("/password-resets")
  public Mono<ResponseEntity<Void>> create(
      @Valid @RequestBody PasswordResetCreateDto request, ServerWebExchange exchange) {
    String traceId = resolveTraceId(exchange);
    return RespUtil.noContent(RespUtil.run(() -> passwordResetService.reset(request, traceId)));
  }

  /**
   * 修改当前登录用户密码。
   *
   * @param request 修改请求体
   * @param exchange 当前请求响应交换对象
   * @return 204 空响应
   */
  @PutMapping("/users/current/password")
  public Mono<ResponseEntity<Void>> change(
      @Valid @RequestBody PasswordChangeDto request, ServerWebExchange exchange) {
    long userId = requireSubject(exchange);
    String traceId = resolveTraceId(exchange);
    return RespUtil.noContent(
        RespUtil.run(() -> passwordResetService.change(userId, request, traceId)));
  }

  /**
   * 读取当前登录用户 id。
   *
   * @param exchange 当前请求响应交换对象
   * @return 用户 id
   */
  private static long requireSubject(ServerWebExchange exchange) {
    Long userId = SubjectContext.getSubject(exchange);
    if (userId == null) {
      throw new PlatformException(ErrorCode.INTERNAL, "服务内部错误");
    }
    return userId;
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
