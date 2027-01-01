package com.wcow.platform.feature.auth;

import com.wcow.platform.common.context.SubjectContext;
import com.wcow.platform.feature.auth.dto.PasswordChangeDto;
import com.wcow.platform.feature.auth.dto.PasswordResetCreateDto;
import com.wcow.platform.web.PlatformExceptionHandler;
import com.wcow.platform.web.TraceContextWebFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * {@link PasswordResetController} 的单元测试。
 *
 * <p>覆盖忘记密码免登录 204、缺少验证码 400、修改密码上下文缺失 500 与登录用户修改密码 204。
 */
class PasswordResetControllerTest {

  /** 密码重置服务 mock。 */
  private PasswordResetService passwordResetService;

  /** 被测控制器。 */
  private PasswordResetController controller;

  /** 初始化公共测试依赖。 */
  @BeforeEach
  void setUp() {
    passwordResetService = Mockito.mock(PasswordResetService.class);
    controller = new PasswordResetController(passwordResetService);
  }

  /**
   * 构建测试客户端。
   *
   * @param withSubject 是否模拟已登录用户
   * @return WebTestClient 实例
   */
  private WebTestClient client(boolean withSubject) {
    if (withSubject) {
      return WebTestClient.bindToController(controller)
          .controllerAdvice(new PlatformExceptionHandler())
          .webFilter(new TraceContextWebFilter())
          .webFilter(
              (exchange, chain) -> {
                SubjectContext.setSubject(exchange, 5L);
                return chain.filter(exchange);
              })
          .build();
    }
    return WebTestClient.bindToController(controller)
        .controllerAdvice(new PlatformExceptionHandler())
        .webFilter(new TraceContextWebFilter())
        .build();
  }

  /** T9：POST /api/password-resets 免登录可访问，成功返回 204 空响应体。 */
  @Test
  void resetWithoutAuthorizationReturnsNoContent() {
    client(false)
        .post()
        .uri("/password-resets")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"email\":\"a@b.com\",\"code\":\"123456\",\"password\":\"newpassword\"}")
        .exchange()
        .expectStatus()
        .isNoContent()
        .expectBody()
        .isEmpty();
    Mockito.verify(passwordResetService)
        .reset(Mockito.any(PasswordResetCreateDto.class), Mockito.anyString());
  }

  /** T10：POST /api/password-resets 缺少 code 返回 400。 */
  @Test
  void resetWithoutCodeReturnsBadRequest() {
    client(false)
        .post()
        .uri("/password-resets")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"email\":\"a@b.com\",\"password\":\"newpassword\"}")
        .exchange()
        .expectStatus()
        .isBadRequest();
    Mockito.verifyNoInteractions(passwordResetService);
  }

  /** T12/T9：PUT /api/users/current/password 上下文缺失返回 500 服务内部错误。 */
  @Test
  void changeWithoutSubjectReturnsInternal() {
    client(false)
        .put()
        .uri("/users/current/password")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"email\":\"a@b.com\",\"code\":\"123456\",\"password\":\"newpassword\"}")
        .exchange()
        .expectStatus()
        .isEqualTo(500)
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("服务内部错误");
    Mockito.verifyNoInteractions(passwordResetService);
  }

  /** T10：PUT /api/users/current/password 无 code 返回 400。 */
  @Test
  void changeWithoutCodeReturnsBadRequest() {
    client(true)
        .put()
        .uri("/users/current/password")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"email\":\"a@b.com\",\"password\":\"newpassword\"}")
        .exchange()
        .expectStatus()
        .isBadRequest();
    Mockito.verifyNoInteractions(passwordResetService);
  }

  /** 登录用户修改密码成功返回 204。 */
  @Test
  void changeWithSubjectReturnsNoContent() {
    client(true)
        .put()
        .uri("/users/current/password")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"email\":\"a@b.com\",\"code\":\"123456\",\"password\":\"newpassword\"}")
        .exchange()
        .expectStatus()
        .isNoContent()
        .expectBody()
        .isEmpty();
    Mockito.verify(passwordResetService)
        .change(Mockito.eq(5L), Mockito.any(PasswordChangeDto.class), Mockito.anyString());
  }
}
