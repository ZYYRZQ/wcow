package com.wcow.platform.web;

import com.wcow.platform.common.error.ErrorMessageDto;
import com.wcow.platform.common.util.RespUtil;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/**
 * 契约已声明但业务尚未实现接口的 501 占位控制器。
 *
 * <p>覆盖 tasks、approvals、events、audit-events 与 metrics 共 8 个操作，统一返回 501 与 {@link ErrorMessageDto}，保证
 * OpenAPI 声明的未实现路径行为与实现一致。
 */
@RestController
public class NotImplementedStubController {

  /**
   * 分页查询任务（未实现）。
   *
   * @return 501 错误响应
   */
  @GetMapping("/tasks")
  public Mono<ResponseEntity<ErrorMessageDto>> listTasks() {
    return notImplemented();
  }

  /**
   * 创建任务（未实现）。
   *
   * @return 501 错误响应
   */
  @PostMapping("/tasks")
  public Mono<ResponseEntity<ErrorMessageDto>> createTask() {
    return notImplemented();
  }

  /**
   * 查询任务详情（未实现）。
   *
   * @param taskId 任务 id
   * @return 501 错误响应
   */
  @GetMapping("/tasks/{taskId}")
  public Mono<ResponseEntity<ErrorMessageDto>> getTask(@PathVariable String taskId) {
    return notImplemented();
  }

  /**
   * 中止任务（未实现）。
   *
   * @param taskId 任务 id
   * @return 501 错误响应
   */
  @DeleteMapping("/tasks/{taskId}")
  public Mono<ResponseEntity<ErrorMessageDto>> deleteTask(@PathVariable String taskId) {
    return notImplemented();
  }

  /**
   * 提交人工审批（未实现）。
   *
   * @param taskId 任务 id
   * @return 501 错误响应
   */
  @PostMapping("/tasks/{taskId}/approvals")
  public Mono<ResponseEntity<ErrorMessageDto>> createTaskApproval(@PathVariable String taskId) {
    return notImplemented();
  }

  /**
   * 查询任务事件（未实现）。
   *
   * @param taskId 任务 id
   * @return 501 错误响应
   */
  @GetMapping("/tasks/{taskId}/events")
  public Mono<ResponseEntity<ErrorMessageDto>> listTaskEvents(@PathVariable String taskId) {
    return notImplemented();
  }

  /**
   * 查询审计事件（未实现）。
   *
   * @return 501 错误响应
   */
  @GetMapping("/audit-events")
  public Mono<ResponseEntity<ErrorMessageDto>> listAuditEvents() {
    return notImplemented();
  }

  /**
   * 查询任务指标（未实现）。
   *
   * @return 501 错误响应
   */
  @GetMapping("/metrics/tasks")
  public Mono<ResponseEntity<ErrorMessageDto>> getTaskMetrics() {
    return notImplemented();
  }

  /**
   * 构造 501 未实现错误响应。
   *
   * @return 501 错误响应
   */
  private static Mono<ResponseEntity<ErrorMessageDto>> notImplemented() {
    return Mono.just(RespUtil.fail(HttpStatus.NOT_IMPLEMENTED, "未实现"));
  }
}
