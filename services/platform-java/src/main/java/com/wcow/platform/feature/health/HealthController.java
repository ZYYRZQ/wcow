package com.wcow.platform.feature.health;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 健康检查接口控制器。
 *
 * <p>提供 /api/health 端点（应用内路径 /health），用于容器探针与调用方确认 platform-app 进程存活状态。
 */
@RestController
public class HealthController {

  /**
   * 返回服务存活状态。
   *
   * @return 固定状态 ok 与服务标识 platform-app 组成的响应体
   */
  @GetMapping("/health")
  public HealthDto health() {
    return new HealthDto("ok", "platform-app");
  }
}
