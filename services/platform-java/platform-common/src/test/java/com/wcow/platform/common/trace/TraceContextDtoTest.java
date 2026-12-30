package com.wcow.platform.common.trace;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * {@link TraceContextDto} 与 {@link TraceConstant} 的单元测试。
 *
 * <p>验证记录字段访问与追踪常量取值符合跨服务约定。
 */
class TraceContextDtoTest {

  /** 验证记录组件访问器返回构造时传入的值。 */
  @Test
  void recordExposesTraceIdAndStep() {
    TraceContextDto context = new TraceContextDto("t-common-1", 3L);
    Assertions.assertEquals("t-common-1", context.traceId());
    Assertions.assertEquals(3L, context.step());
  }

  /** 验证追踪常量取值与跨服务约定一致。 */
  @Test
  void constantsMatchProtocol() {
    Assertions.assertEquals("X-Trace-Id", TraceConstant.TRACE_ID_HEADER);
    Assertions.assertEquals("X-Trace-Step", TraceConstant.TRACE_STEP_HEADER);
    Assertions.assertEquals("wcow.traceContext", TraceConstant.TRACE_CONTEXT_ATTRIBUTE);
    Assertions.assertEquals("traceId", TraceConstant.TRACE_ID_CONTEXT_KEY);
    Assertions.assertEquals("step", TraceConstant.TRACE_STEP_CONTEXT_KEY);
    Assertions.assertEquals(1L, TraceConstant.DEFAULT_STEP);
  }
}
