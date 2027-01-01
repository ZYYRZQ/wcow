package com.wcow.platform.feature.audit.api;

/**
 * 审计日志服务接口。
 *
 * <p>业务模块只调用 {@link #record} 把审计事件追加到 Redis 缓冲，不等待落库。
 */
public interface IAuditLogService {

  /**
   * 记录一条审计事件到缓冲队列。
   *
   * @param actorId 操作者用户 id
   * @param action 动作标识，最长 32 字符
   * @param result 操作结果，0 成功，1 失败，2 拒绝
   * @param detailJson 脱敏详情 JSON 对象字符串，可为 null 或空串
   * @param traceId 链路追踪 id
   */
  void record(long actorId, String action, int result, String detailJson, String traceId);
}
