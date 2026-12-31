package com.wcow.platform.web;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.ProblemDto;
import com.wcow.platform.common.trace.TraceConstant;
import com.wcow.platform.common.trace.TraceContextDto;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * 契约已声明但业务尚未实现接口的 501 占位控制器。
 *
 * <p>覆盖 tasks、approvals、events、audit-events 与 metrics 共 8 个操作，统一返回 501 与 {@link ProblemDto}，保证
 * OpenAPI 声明的未实现路径行为与实现一致。
 */
@RestController
public class NotImplementedStubController {

  /**
   * 分页查询任务（未实现）。
   *
   * @param exchange 当前请求响应交换对象
   * @return 501 问题详情响应
   */
  @GetMapping("/api/v1/tasks")
  public Mono<ResponseEntity<ProblemDto>> listTasks(ServerWebExchange exchange) {
    return notImplemented(exchange);
  }

  /**
   * 创建任务（未实现）。
   *
   * @param exchange 当前请求响应交换对象
   * @return 501 问题详情响应
   */
  @PostMapping("/api/v1/tasks")
  public Mono<ResponseEntity<ProblemDto>> createTask(ServerWebExchange exchange) {
    return notImplemented(exchange);
  }

  /**
   * 查询任务详情（未实现）。
   *
   * @param taskId 任务 id
   * @param exchange 当前请求响应交换对象
   * @return 501 问题详情响应
   */
  @GetMapping("/api/v1/tasks/{taskId}")
  public Mono<ResponseEntity<ProblemDto>> getTask(
      @PathVariable String taskId, ServerWebExchange exchange) {
    return notImplemented(exchange);
  }

  /**
   * 中止任务（未实现）。
   *
   * @param taskId 任务 id
   * @param exchange 当前请求响应交换对象
   * @return 501 问题详情响应
   */
  @DeleteMapping("/api/v1/tasks/{taskId}")
  public Mono<ResponseEntity<ProblemDto>> deleteTask(
      @PathVariable String taskId, ServerWebExchange exchange) {
    return notImplemented(exchange);
  }

  /**
   * 提交人工审批（未实现）。
   *
   * @param taskId 任务 id
   * @param exchange 当前请求响应交换对象
   * @return 501 问题详情响应
   */
  @PostMapping("/api/v1/tasks/{taskId}/approvals")
  public Mono<ResponseEntity<ProblemDto>> createTaskApproval(
      @PathVariable String taskId, ServerWebExchange exchange) {
    return notImplemented(exchange);
  }

  /**
   * 查询任务事件（未实现）。
   *
   * @param taskId 任务 id
   * @param exchange 当前请求响应交换对象
   * @return 501 问题详情响应
   */
  @GetMapping("/api/v1/tasks/{taskId}/events")
  public Mono<ResponseEntity<ProblemDto>> listTaskEvents(
      @PathVariable String taskId, ServerWebExchange exchange) {
    return notImplemented(exchange);
  }

  /**
   * 查询审计事件（未实现）。
   *
   * @param exchange 当前请求响应交换对象
   * @return 501 问题详情响应
   */
  @GetMapping("/api/v1/audit-events")
  public Mono<ResponseEntity<ProblemDto>> listAuditEvents(ServerWebExchange exchange) {
    return notImplemented(exchange);
  }

  /**
   * 查询任务指标（未实现）。
   *
   * @param exchange 当前请求响应交换对象
   * @return 501 问题详情响应
   */
  @GetMapping("/api/v1/metrics/tasks")
  public Mono<ResponseEntity<ProblemDto>> getTaskMetrics(ServerWebExchange exchange) {
    return notImplemented(exchange);
  }

  /**
   * 构造 501 未实现问题详情响应。
   *
   * @param exchange 当前请求响应交换对象
   * @return 501 问题详情响应
   */
  private static Mono<ResponseEntity<ProblemDto>> notImplemented(ServerWebExchange exchange) {
    TraceContextDto trace = resolveTrace(exchange);
    ProblemDto body =
        ProblemDto.create(
            ErrorCode.NOT_IMPLEMENTED,
            ErrorCode.NOT_IMPLEMENTED.getHttpStatus(),
            "未实现",
            exchange.getRequest().getPath().value(),
            trace.traceId(),
            null);
    return Mono.just(
        ResponseEntity.status(HttpStatus.NOT_IMPLEMENTED)
            .contentType(MediaType.APPLICATION_PROBLEM_JSON)
            .body(body));
  }

  /**
   * 从交换属性读取追踪上下文，缺失时兜底生成并写回。
   *
   * @param exchange 当前请求响应交换对象
   * @return 追踪上下文
   */
  private static TraceContextDto resolveTrace(ServerWebExchange exchange) {
    TraceContextDto trace = exchange.getAttribute(TraceConstant.TRACE_CONTEXT_ATTRIBUTE);
    if (trace != null) {
      return trace;
    }
    TraceContextDto fallback =
        new TraceContextDto(
            UUID.randomUUID().toString().replace("-", ""), TraceConstant.DEFAULT_STEP);
    exchange.getAttributes().put(TraceConstant.TRACE_CONTEXT_ATTRIBUTE, fallback);
    return fallback;
  }
}
