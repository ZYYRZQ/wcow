package com.wcow.platform.web;

import com.wcow.platform.common.trace.TraceConstant;
import com.wcow.platform.common.trace.TraceContextDto;
import com.wcow.platform.logging.TraceContextLog;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * 平台链路追踪过滤器。
 *
 * <p>为每个请求解析或生成追踪上下文，写入 exchange 属性与响应头，并在响应完成后记录访问日志。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceContextWebFilter implements WebFilter {

  private static final Logger log = LoggerFactory.getLogger(TraceContextWebFilter.class);

  /** 健康检查路径集合（应用内路径），命中且状态码小于 400 时跳过访问日志，避免容器探针日志噪声。 */
  private static final Set<String> HEALTH_PATHS = Set.of("/health", "/actuator/health");

  /**
   * 解析追踪上下文并包裹下游调用链，响应完成后记录访问日志。
   *
   * @param exchange 当前请求响应交换对象
   * @param chain 过滤器链
   * @return 下游处理完成信号
   */
  @Override
  public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
    TraceContextDto trace = resolveTrace(exchange);
    exchange.getAttributes().put(TraceConstant.TRACE_CONTEXT_ATTRIBUTE, trace);
    exchange.getResponse().getHeaders().set(TraceConstant.TRACE_ID_HEADER, trace.traceId());
    exchange
        .getResponse()
        .getHeaders()
        .set(TraceConstant.TRACE_STEP_HEADER, Long.toString(trace.step()));
    long start = System.nanoTime();
    return chain
        .filter(exchange)
        .doFinally(
            signal -> {
              long durationMs = (System.nanoTime() - start) / 1_000_000L;
              logAccess(exchange, durationMs);
            });
  }

  /**
   * 从请求头解析追踪上下文。
   *
   * @param exchange 当前请求响应交换对象
   * @return 解析或生成的追踪上下文
   */
  private TraceContextDto resolveTrace(ServerWebExchange exchange) {
    String headerTraceId =
        exchange.getRequest().getHeaders().getFirst(TraceConstant.TRACE_ID_HEADER);
    String traceId =
        StringUtils.hasText(headerTraceId)
            ? headerTraceId.strip()
            : UUID.randomUUID().toString().replace("-", "");
    long step =
        parseStep(exchange.getRequest().getHeaders().getFirst(TraceConstant.TRACE_STEP_HEADER));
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
   * 记录访问日志，级别按响应状态码映射。
   *
   * @param exchange 当前请求响应交换对象
   * @param durationMs 请求处理耗时毫秒数
   */
  private void logAccess(ServerWebExchange exchange, long durationMs) {
    TraceContextDto trace = exchange.getAttribute(TraceConstant.TRACE_CONTEXT_ATTRIBUTE);
    // 上下文缺失时兜底构造，保证访问日志仍可输出
    if (trace == null) {
      trace =
          new TraceContextDto(
              UUID.randomUUID().toString().replace("-", ""), TraceConstant.DEFAULT_STEP);
    }
    HttpStatusCode statusCode = exchange.getResponse().getStatusCode();
    int status = statusCode == null ? 200 : statusCode.value();
    String method =
        exchange.getRequest().getMethod() == null ? "" : exchange.getRequest().getMethod().name();
    String path = exchange.getRequest().getPath().value();
    String applicationPath = exchange.getRequest().getPath().pathWithinApplication().value();
    // 健康检查成功请求不记录访问日志，异常状态仍保留日志便于排障
    if (status < 400 && HEALTH_PATHS.contains(applicationPath)) {
      return;
    }
    String message =
        "request completed method="
            + method
            + " path="
            + path
            + " status="
            + status
            + " durationMs="
            + durationMs;
    // 5xx 记 ERROR，4xx 记 WARN，其余记 INFO
    if (status >= 500) {
      TraceContextLog.error(log, trace, message, null);
    } else if (status >= 400) {
      TraceContextLog.warn(log, trace, message);
    } else {
      TraceContextLog.info(log, trace, message);
    }
  }
}
