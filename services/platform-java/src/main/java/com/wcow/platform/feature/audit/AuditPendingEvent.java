package com.wcow.platform.feature.audit;

/**
 * 审计缓冲事件载体。
 *
 * <p>序列化为 JSON 后追加到 Redis LIST {@code wcow:audit:pending}，由定时消费者落库 {@code audit_logs}。
 *
 * @param traceId 链路追踪 id，32 位去连字符 UUID
 * @param actorType 操作者类型，固定 0 表示用户
 * @param actorId 操作者用户 id
 * @param action 动作标识，如 auth.login
 * @param result 操作结果，0 成功
 * @param detail 脱敏详情 JSON 对象字符串，可为 null
 * @param created ISO 偏移时间字符串
 */
public record AuditPendingEvent(
    String traceId,
    int actorType,
    long actorId,
    String action,
    int result,
    String detail,
    String created) {}
