package com.wcow.platform.feature.user;

import com.wcow.platform.feature.user.dto.UserCreateDto;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * {@link UserController} 的单元测试。
 *
 * <p>验证注册请求体注解校验边界，displayName 超过 20 字符、密码不足 8 位、缺少验证码与验证码含字母均返回 400 与仅含 message 的错误响应，注册成功返回 201 与
 * Location 响应头且无响应体。
 */
class UserControllerTest {

  /**
   * 构建挂载用户控制器与统一异常处理的测试客户端。
   *
   * @param service 用户服务 mock
   * @return WebTestClient 实例
   */
  private WebTestClient client(UserService service) {
    return WebTestClient.bindToController(new UserController(service))
        .controllerAdvice(new com.wcow.platform.web.PlatformExceptionHandler())
        .build();
  }

  /** T8：displayName 21 字符返回 400 与参数非法消息。 */
  @Test
  void displayNameTooLongReturnsBadRequest() {
    UserService service = Mockito.mock(UserService.class);
    client(service)
        .post()
        .uri("/users")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(
            "{\"email\":\"a@b.com\",\"password\":\"password1\",\"displayName\":\""
                + "a".repeat(21)
                + "\",\"code\":\"123456\"}")
        .exchange()
        .expectStatus()
        .isBadRequest()
        .expectHeader()
        .contentType(MediaType.APPLICATION_JSON)
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("参数非法");
    Mockito.verifyNoInteractions(service);
  }

  /** 密码不足 8 位与邮箱非法返回 400。 */
  @Test
  void shortPasswordAndInvalidEmailReturnBadRequest() {
    UserService service = Mockito.mock(UserService.class);
    client(service)
        .post()
        .uri("/users")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(
            "{\"email\":\"not-email\",\"password\":\"short\",\"displayName\":\"alice\",\"code\":\"123456\"}")
        .exchange()
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("参数非法");
    Mockito.verifyNoInteractions(service);
  }

  /** T7：缺少 code 字段返回 400 INVALID_ARGUMENT。 */
  @Test
  void missingCodeReturnsBadRequest() {
    UserService service = Mockito.mock(UserService.class);
    client(service)
        .post()
        .uri("/users")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"email\":\"a@b.com\",\"password\":\"password1\",\"displayName\":\"alice\"}")
        .exchange()
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("参数非法");
    Mockito.verifyNoInteractions(service);
  }

  /** T8：code 含字母返回 400 验证码格式非法。 */
  @Test
  void invalidCodeReturnsBadRequest() {
    UserService service = Mockito.mock(UserService.class);
    client(service)
        .post()
        .uri("/users")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(
            "{\"email\":\"a@b.com\",\"password\":\"password1\",\"displayName\":\"alice\",\"code\":\"12ab56\"}")
        .exchange()
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("参数非法");
    Mockito.verifyNoInteractions(service);
  }

  /** T9：注册成功返回 201、Location 响应头与空响应体。 */
  @Test
  void createReturnsCreatedWithLocation() {
    UserService service = Mockito.mock(UserService.class);
    Mockito.when(service.create(Mockito.any(UserCreateDto.class), Mockito.anyString()))
        .thenReturn(
            new com.wcow.platform.feature.user.dto.UserDto(
                "8", "a@b.com", "alice", "2026-12-31T00:00:00Z"));
    client(service)
        .post()
        .uri("/users")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(
            "{\"email\":\"a@b.com\",\"password\":\"password1\",\"displayName\":\"alice\",\"code\":\"123456\"}")
        .exchange()
        .expectStatus()
        .isCreated()
        .expectHeader()
        .valueEquals("Location", "/api/users/8")
        .expectBody()
        .isEmpty();
  }
}
