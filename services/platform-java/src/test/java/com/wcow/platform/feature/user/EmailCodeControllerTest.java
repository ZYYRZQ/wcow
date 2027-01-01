package com.wcow.platform.feature.user;

import com.wcow.platform.feature.email.api.EmailCodeScene;
import com.wcow.platform.feature.email.api.IEmailCodeService;
import com.wcow.platform.feature.user.api.IUserService;
import com.wcow.platform.web.PlatformExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * {@link EmailCodeController} 的单元测试。
 *
 * <p>覆盖注册场景邮箱已存在 409、密码重置场景邮箱不存在 404 与合法发码 204 空响应体。
 */
class EmailCodeControllerTest {

  /** 邮箱验证码服务 mock。 */
  private IEmailCodeService emailCodeService;

  /** 用户服务 mock。 */
  private IUserService userService;

  /** 被测控制器。 */
  private EmailCodeController controller;

  /** 初始化公共测试依赖。 */
  @BeforeEach
  void setUp() {
    emailCodeService = Mockito.mock(IEmailCodeService.class);
    userService = Mockito.mock(IUserService.class);
    controller = new EmailCodeController(emailCodeService, userService);
  }

  /**
   * 构建测试客户端。
   *
   * @return WebTestClient 实例
   */
  private WebTestClient client() {
    return WebTestClient.bindToController(controller)
        .controllerAdvice(new PlatformExceptionHandler())
        .build();
  }

  /** T9：注册场景邮箱已存在返回 409 CONFLICT。 */
  @Test
  void registerSceneWithExistingEmailReturnsConflict() {
    Mockito.when(userService.findIdByEmail("a@b.com")).thenReturn(1L);
    client()
        .post()
        .uri("/email-codes/registrations")
        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .bodyValue("email=a@b.com")
        .exchange()
        .expectStatus()
        .isEqualTo(409)
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("用户已存在");
    Mockito.verifyNoInteractions(emailCodeService);
  }

  /** T10：密码重置场景邮箱不存在返回 404 NOT_FOUND。 */
  @Test
  void passwordResetSceneWithMissingEmailReturnsNotFound() {
    Mockito.when(userService.findIdByEmail("a@b.com")).thenReturn(null);
    client()
        .post()
        .uri("/email-codes/password-resets")
        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .bodyValue("email=a@b.com")
        .exchange()
        .expectStatus()
        .isNotFound()
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("用户不存在");
    Mockito.verifyNoInteractions(emailCodeService);
  }

  /** T11：合法请求返回 204 且响应体为空，验证码只入邮箱。 */
  @Test
  void validRegisterRequestReturnsNoContent() {
    Mockito.when(userService.findIdByEmail("a@b.com")).thenReturn(null);
    client()
        .post()
        .uri("/email-codes/registrations")
        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .bodyValue("email=a@b.com")
        .exchange()
        .expectStatus()
        .isNoContent()
        .expectBody()
        .isEmpty();
    Mockito.verify(emailCodeService).send("a@b.com", EmailCodeScene.REGISTER);
  }
}
