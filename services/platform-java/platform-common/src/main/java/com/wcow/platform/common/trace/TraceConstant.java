package com.wcow.platform.common.trace;

/**
 * 链路追踪常量定义。
 *
 * <p>集中声明追踪请求头名称、请求属性名、日志上下文键与默认步骤序号， 供 platform-app 与 platform-gateway 共同引用。
 */
public final class TraceConstant {

  /** 跨服务透传 traceId 的 HTTP 请求头名称。 */
  public static final String TRACE_ID_HEADER = "X-Trace-Id";

  /** 跨服务透传步骤序号的 HTTP 请求头名称。 */
  public static final String TRACE_STEP_HEADER = "X-Trace-Step";

  /** 请求或交换属性中存放 TraceContextDto 的键名。 */
  public static final String TRACE_CONTEXT_ATTRIBUTE = "wcow.traceContext";

  /** Log4j2 ThreadContext 中存放 traceId 的键名。 */
  public static final String TRACE_ID_CONTEXT_KEY = "traceId";

  /** Log4j2 ThreadContext 中存放 step 的键名。 */
  public static final String TRACE_STEP_CONTEXT_KEY = "step";

  /** 请求未携带合法步骤序号时使用的默认步骤值。 */
  public static final long DEFAULT_STEP = 1L;

  /** 私有构造，禁止实例化常量类。 */
  private TraceConstant() {}
}
