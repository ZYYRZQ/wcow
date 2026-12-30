package com.wcow.platform.app;

import com.wcow.platform.app.health.HealthController;
import com.wcow.platform.app.web.GlobalExceptionHandler;
import com.wcow.platform.app.web.TraceIdFilter;
import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * {@link GlobalExceptionHandler} 的单元测试。
 *
 * <p>使用 standalone MockMvc 挂载测试控制器、全局异常处理器与 traceId 过滤器， 验证平台异常、未知路径与未预期异常均返回契约约定的错误结构。
 */
class GlobalExceptionHandlerTest {

  /**
   * 构建独立 MockMvc 环境，注册健康控制器、测试错误控制器、全局异常处理器与 traceId 过滤器。
   *
   * @return 配置完成的 MockMvc 实例
   */
  private MockMvc mockMvc() {
    return MockMvcBuilders.standaloneSetup(new HealthController(), new ErrorController())
        .setControllerAdvice(new GlobalExceptionHandler())
        .addFilters(new TraceIdFilter())
        .build();
  }

  /**
   * 验证抛出 NOT_FOUND 平台异常时返回 404 与对应错误字段，且错误响应 traceId 与请求头一致。
   *
   * @throws Exception 请求执行异常
   */
  @Test
  void platformExceptionReturnsNotFoundErrorDto() throws Exception {
    mockMvc()
        .perform(
            MockMvcRequestBuilders.get("/api/v1/test/not-found").header("X-Trace-Id", "t-java-err"))
        .andExpect(MockMvcResultMatchers.status().isNotFound())
        .andExpect(MockMvcResultMatchers.jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(MockMvcResultMatchers.jsonPath("$.message").value("任务不存在"))
        .andExpect(MockMvcResultMatchers.jsonPath("$.retryable").value(false))
        .andExpect(MockMvcResultMatchers.jsonPath("$.traceId").value("t-java-err"));
  }

  /**
   * 验证访问未知路径时返回 404 的 NOT_FOUND 错误响应。
   *
   * @throws Exception 请求执行异常
   */
  @Test
  void unknownPathReturnsNotFoundErrorDto() throws Exception {
    mockMvc()
        .perform(MockMvcRequestBuilders.get("/api/v1/none"))
        .andExpect(MockMvcResultMatchers.status().isNotFound())
        .andExpect(MockMvcResultMatchers.jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(MockMvcResultMatchers.jsonPath("$.retryable").value(false));
  }

  /**
   * 验证未预期异常被兜底为 500 的 INTERNAL 错误响应。
   *
   * @throws Exception 请求执行异常
   */
  @Test
  void unexpectedExceptionReturnsInternalErrorDto() throws Exception {
    mockMvc()
        .perform(MockMvcRequestBuilders.get("/api/v1/test/boom"))
        .andExpect(MockMvcResultMatchers.status().isInternalServerError())
        .andExpect(MockMvcResultMatchers.jsonPath("$.code").value("INTERNAL"))
        .andExpect(MockMvcResultMatchers.jsonPath("$.message").value("服务内部错误"))
        .andExpect(MockMvcResultMatchers.jsonPath("$.retryable").value(false));
  }

  /** 测试专用错误控制器，提供触发各类异常场景的端点。 */
  @RestController
  static class ErrorController {

    /** 抛出 NOT_FOUND 平台异常。 */
    @GetMapping("/api/v1/test/not-found")
    void notFound() {
      throw new PlatformException(ErrorCode.NOT_FOUND, "任务不存在");
    }

    /**
     * 抛出资源未找到异常，模拟访问不存在路径的场景。
     *
     * @throws Exception 资源未找到异常
     */
    @GetMapping("/api/v1/none")
    void none() throws Exception {
      throw new NoResourceFoundException(HttpMethod.GET, "/api/v1/none", "not found");
    }

    /** 抛出未预期运行时异常。 */
    @GetMapping("/api/v1/test/boom")
    void boom() {
      throw new IllegalStateException("boom");
    }
  }
}
