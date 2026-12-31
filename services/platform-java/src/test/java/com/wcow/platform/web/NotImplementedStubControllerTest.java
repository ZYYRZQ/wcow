package com.wcow.platform.web;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * {@link NotImplementedStubController} 的单元测试。
 *
 * <p>验证契约声明但尚未实现的业务路径返回 501 与 RFC 9457 问题详情载体。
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

  /** T12：GET /api/v1/tasks 返回 501 NOT_IMPLEMENTED 问题详情。 */
  @Test
  void listTasksReturnsNotImplementedProblem() {
    webClient()
        .get()
        .uri("/api/v1/tasks")
        .exchange()
        .expectStatus()
        .isEqualTo(501)
        .expectHeader()
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("NOT_IMPLEMENTED")
        .jsonPath("$.type")
        .isEqualTo("https://wcow.local/errors/not-implemented")
        .jsonPath("$.status")
        .isEqualTo(501)
        .jsonPath("$.instance")
        .isEqualTo("/api/v1/tasks");
  }

  /** 其余未实现路径同样返回 501 问题详情。 */
  @Test
  void otherStubPathsReturnNotImplementedProblem() {
    WebTestClient client = webClient();
    client
        .get()
        .uri("/api/v1/audit-events")
        .exchange()
        .expectStatus()
        .isEqualTo(501)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("NOT_IMPLEMENTED");
    client
        .get()
        .uri("/api/v1/metrics/tasks")
        .exchange()
        .expectStatus()
        .isEqualTo(501)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("NOT_IMPLEMENTED");
    client
        .post()
        .uri("/api/v1/tasks/1/approvals")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{}")
        .exchange()
        .expectStatus()
        .isEqualTo(501)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("NOT_IMPLEMENTED");
  }
}
