package com.wcow.platform.app.web;

import com.wcow.platform.common.trace.TraceConstant;
import com.wcow.platform.common.trace.TraceContextDto;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import java.util.UUID;
import org.apache.logging.log4j.ThreadContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 链路追踪过滤器。
 *
 * <p>为每个请求解析或生成 {@link TraceContextDto}：读取请求头 X-Trace-Id 与 X-Trace-Step， 写入请求属性与 Log4j2
 * ThreadContext，回写响应头，并在请求完成后记录访问日志。
 */
@Component
public class TraceIdFilter extends OncePerRequestFilter {

  private static final Logger log = LoggerFactory.getLogger(TraceIdFilter.class);

  /** 健康检查路径集合，命中且状态码小于 400 时跳过访问日志，避免容器探针日志噪声。 */
  private static final Set<String> HEALTH_PATHS = Set.of("/api/v1/health", "/actuator/health");

  /**
   * 在请求进入业务处理前注入追踪上下文，请求完成后记录访问日志并清理线程上下文。
   *
   * @param request 当前 HTTP 请求
   * @param response 当前 HTTP 响应
   * @param filterChain 过滤器链，继续向后传递请求
   * @throws ServletException 下游过滤器或业务抛出的 Servlet 异常
   * @throws IOException 下游过滤器或业务抛出的 IO 异常
   */
  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    TraceContextDto trace = resolveTrace(request);
    request.setAttribute(TraceConstant.TRACE_CONTEXT_ATTRIBUTE, trace);
    ThreadContext.put(TraceConstant.TRACE_ID_CONTEXT_KEY, trace.traceId());
    ThreadContext.put(TraceConstant.TRACE_STEP_CONTEXT_KEY, Long.toString(trace.step()));
    response.setHeader(TraceConstant.TRACE_ID_HEADER, trace.traceId());
    response.setHeader(TraceConstant.TRACE_STEP_HEADER, Long.toString(trace.step()));
    long start = System.nanoTime();
    try {
      filterChain.doFilter(request, response);
      long durationMs = (System.nanoTime() - start) / 1_000_000L;
      // 健康检查成功请求不记录访问日志，异常状态仍保留日志便于排障
      if (!isHealthCheck(request.getRequestURI(), response.getStatus())) {
        logAccess(request, response, durationMs);
      }
    } finally {
      ThreadContext.clearAll();
    }
  }

  /**
   * 从请求头解析追踪上下文。
   *
   * @param request 当前 HTTP 请求
   * @return 解析或生成的追踪上下文
   */
  private TraceContextDto resolveTrace(HttpServletRequest request) {
    String headerTraceId = request.getHeader(TraceConstant.TRACE_ID_HEADER);
    String traceId =
        StringUtils.hasText(headerTraceId)
            ? headerTraceId.strip()
            : UUID.randomUUID().toString().replace("-", "");
    long step = parseStep(request.getHeader(TraceConstant.TRACE_STEP_HEADER));
    return new TraceContextDto(traceId, step);
  }

  /**
   * 解析步骤序号请求头。
   *
   * @param value 请求头原始值
   * @return 合法正整数原值；缺失、非法或小于 1 时返回默认步骤 1
   */
  private long parseStep(String value) {
    if (!StringUtils.hasText(value)) {
      return TraceConstant.DEFAULT_STEP;
    }
    try {
      long step = Long.parseLong(value.strip());
      return step >= 1 ? step : TraceConstant.DEFAULT_STEP;
    } catch (NumberFormatException exception) {
      return TraceConstant.DEFAULT_STEP;
    }
  }

  /**
   * 判断是否为成功响应下的健康检查请求。
   *
   * @param path 请求路径
   * @param status 响应状态码
   * @return 命中健康检查路径且状态码小于 400 时返回 true
   */
  private boolean isHealthCheck(String path, int status) {
    return status < 400 && HEALTH_PATHS.contains(path);
  }

  /**
   * 记录访问日志，级别按响应状态码映射。
   *
   * @param request 当前 HTTP 请求
   * @param response 当前 HTTP 响应
   * @param durationMs 请求处理耗时毫秒数
   */
  private void logAccess(
      HttpServletRequest request, HttpServletResponse response, long durationMs) {
    int status = response.getStatus();
    String message =
        "request completed method="
            + request.getMethod()
            + " path="
            + request.getRequestURI()
            + " status="
            + status
            + " durationMs="
            + durationMs;
    // 5xx 记 ERROR，4xx 记 WARN，其余记 INFO
    if (status >= 500) {
      log.error(message);
    } else if (status >= 400) {
      log.warn(message);
    } else {
      log.info(message);
    }
  }
}
