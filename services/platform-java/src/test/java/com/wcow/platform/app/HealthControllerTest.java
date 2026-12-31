package com.wcow.platform.app;

import com.wcow.platform.app.health.HealthController;
import com.wcow.platform.web.PlatformExceptionHandler;
import com.wcow.platform.web.TraceContextWebFilter;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * {@link HealthController} 的单元测试。
 *
 * <p>验证健康检查端点返回 200、追踪响应头以及固定的状态与服务标识 JSON。
 */
class HealthControllerTest {

  /** 验证 /api/v1/health 返回 ok 状态与 platform-app 服务标识。 */
  @Test
  void healthReturnsOk() {
    WebTestClient client =
        WebTestClient.bindToController(new HealthController())
            .controllerAdvice(new PlatformExceptionHandler())
            .webFilter(new TraceContextWebFilter())
            .build();

    client
        .get()
        .uri("/api/v1/health")
        .exchange()
        .expectStatus()
        .isOk()
        .expectHeader()
        .exists("X-Trace-Id")
        .expectHeader()
        .valueEquals("X-Trace-Step", "1")
        .expectBody()
        .json("{\"status\":\"ok\",\"service\":\"platform-app\"}");
  }
}
