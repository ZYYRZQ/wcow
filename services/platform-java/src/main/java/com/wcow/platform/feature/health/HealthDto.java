package com.wcow.platform.feature.health;

/**
 * 健康检查响应载体。
 *
 * @param status 服务状态，正常时为 ok
 * @param service 服务名称标识
 */
public record HealthDto(String status, String service) {}
