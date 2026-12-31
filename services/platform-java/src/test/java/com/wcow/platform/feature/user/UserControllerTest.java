package com.wcow.platform.feature.user;

import com.wcow.platform.feature.user.dto.UserCreateDto;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * {@link UserController} 的单元测试。
 *
 * <p>验证注册请求体注解校验边界，displayName 超过 20 字符与密码不足 8 位均返回 400 INVALID_ARGUMENT。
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

  /** R2：displayName 21 字符返回 400。 */
  @Test
  void displayNameTooLongReturnsBadRequest() {
    UserService service = Mockito.mock(UserService.class);
    client(service)
        .post()
        .uri("/api/v1/users")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue(
            "{\"email\":\"a@b.com\",\"password\":\"password1\",\"displayName\":\""
                + "a".repeat(21)
                + "\"}")
        .exchange()
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("INVALID_ARGUMENT");
    Mockito.verifyNoInteractions(service);
  }

  /** 密码不足 8 位与邮箱非法返回 400。 */
  @Test
  void shortPasswordAndInvalidEmailReturnBadRequest() {
    UserService service = Mockito.mock(UserService.class);
    client(service)
        .post()
        .uri("/api/v1/users")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"email\":\"not-email\",\"password\":\"short\",\"displayName\":\"alice\"}")
        .exchange()
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("INVALID_ARGUMENT");
    Mockito.verifyNoInteractions(service);
  }

  /** 注册成功返回 201 与 Location 响应头。 */
  @Test
  void createReturnsCreatedWithLocation() {
    UserService service = Mockito.mock(UserService.class);
    Mockito.when(service.create(Mockito.any(UserCreateDto.class)))
        .thenReturn(
            new com.wcow.platform.feature.user.dto.UserDto(
                "8", "a@b.com", "alice", "2026-12-31T00:00:00Z"));
    client(service)
        .post()
        .uri("/api/v1/users")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"email\":\"a@b.com\",\"password\":\"password1\",\"displayName\":\"alice\"}")
        .exchange()
        .expectStatus()
        .isCreated()
        .expectHeader()
        .valueEquals("Location", "/api/v1/users/8")
        .expectBody()
        .jsonPath("$.id")
        .isEqualTo("8");
  }
}
