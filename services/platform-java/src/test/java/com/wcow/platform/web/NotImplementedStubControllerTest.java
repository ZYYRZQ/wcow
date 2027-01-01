package com.wcow.platform.web;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * {@link NotImplementedStubController} 的单元测试。
 *
 * <p>验证契约声明但尚未实现的业务路径返回 501 与仅含 message 字段的错误响应。
 */
class NotImplementedStubControllerTest {

  /**
   * 构建挂载占位控制器与追踪过滤器的测试客户端。
   *
   * @return WebTestClient 实例
   */
  private WebTestClient webClient() {
    return WebTestClient.bindToController(new NotImplementedStubController())
        .webFilter(new TraceContextWebFilter())
        .build();
  }

  /** T24：GET /tasks 返回 501 与未实现消息。 */
  @Test
  void listTasksReturnsNotImplementedMessage() {
    webClient()
        .get()
        .uri("/tasks")
        .exchange()
        .expectStatus()
        .isEqualTo(501)
        .expectHeader()
        .contentType(MediaType.APPLICATION_JSON)
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("未实现");
  }

  /** 其余未实现路径同样返回 501 与未实现消息。 */
  @Test
  void otherStubPathsReturnNotImplementedMessage() {
    WebTestClient client = webClient();
    client
        .get()
        .uri("/audit-events")
        .exchange()
        .expectStatus()
        .isEqualTo(501)
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("未实现");
    client
        .get()
        .uri("/metrics/tasks")
        .exchange()
        .expectStatus()
        .isEqualTo(501)
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("未实现");
    client
        .post()
        .uri("/tasks/1/approvals")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{}")
        .exchange()
        .expectStatus()
        .isEqualTo(501)
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("未实现");
  }
}
