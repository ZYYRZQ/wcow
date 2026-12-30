package com.wcow.platform.app;

import com.wcow.platform.app.health.HealthController;
import com.wcow.platform.app.web.GlobalExceptionHandler;
import com.wcow.platform.app.web.TraceIdFilter;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * {@link HealthController} 的单元测试。
 *
 * <p>验证健康检查端点返回 200 以及固定的状态与服务标识 JSON。
 */
class HealthControllerTest {

  /**
   * 验证 /api/v1/health 返回 ok 状态与 platform-app 服务标识。
   *
   * @throws Exception 请求执行异常
   */
  @Test
  void healthReturnsOk() throws Exception {
    MockMvc mockMvc =
        MockMvcBuilders.standaloneSetup(new HealthController())
            .setControllerAdvice(new GlobalExceptionHandler())
            .addFilters(new TraceIdFilter())
            .build();

    mockMvc
        .perform(MockMvcRequestBuilders.get("/api/v1/health"))
        .andExpect(MockMvcResultMatchers.status().isOk())
        .andExpect(MockMvcResultMatchers.header().exists("X-Trace-Id"))
        .andExpect(MockMvcResultMatchers.header().string("X-Trace-Step", "1"))
        .andExpect(
            MockMvcResultMatchers.content()
                .json("{\"status\":\"ok\",\"service\":\"platform-app\"}"));
  }
}
