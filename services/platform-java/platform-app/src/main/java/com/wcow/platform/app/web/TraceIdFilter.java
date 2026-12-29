package com.wcow.platform.app.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 链路追踪标识过滤器。
 *
 * <p>为每个请求生成或透传 traceId：优先读取请求头 X-Trace-Id，缺失时生成 UUID； 随后写入请求属性供异常处理器使用，并回写到响应头 X-Trace-Id。
 */
@Component
public class TraceIdFilter extends OncePerRequestFilter {

  /** 请求属性名，用于在请求生命周期内共享 traceId。 */
  public static final String TRACE_ID_ATTRIBUTE = "wcow.traceId";

  /** HTTP 头名称，用于跨服务透传 traceId。 */
  public static final String TRACE_ID_HEADER = "X-Trace-Id";

  /**
   * 在请求进入业务处理前注入 traceId，并确保响应头携带同一 traceId。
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
    String traceId = request.getHeader(TRACE_ID_HEADER);
    // 请求头未携带有效 traceId 时生成新的 UUID
    if (!StringUtils.hasText(traceId)) {
      traceId = UUID.randomUUID().toString();
    }
    request.setAttribute(TRACE_ID_ATTRIBUTE, traceId);
    response.setHeader(TRACE_ID_HEADER, traceId);
    filterChain.doFilter(request, response);
  }
}
