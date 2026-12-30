package com.wcow.platform.common.trace;

/**
 * 链路追踪上下文数据载体。
 *
 * @param traceId 链路追踪标识，非空字符串
 * @param step 当前服务在单条 trace 内的业务步骤序号，最小为 1
 */
public record TraceContextDto(String traceId, long step) {}
