package com.wcow.platform.feature.audit;

import com.wcow.platform.common.serialization.JsonSerializer;
import com.wcow.platform.common.util.RedisUtil;
import com.wcow.platform.feature.audit.api.IAuditLogService;
import java.time.OffsetDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 审计日志服务实现。
 *
 * <p>只把审计事件 JSON 追加到 Redis LIST {@code wcow:audit:pending}，不直接写数据库； 序列化或 Redis 异常只记录 ERROR
 * 日志，不抛出，不阻断业务响应。
 */
@Service
public class AuditLogService implements IAuditLogService {

  private static final Logger log = LoggerFactory.getLogger(AuditLogService.class);

  /** 审计缓冲 LIST key。 */
  private static final String PENDING_KEY = "wcow:audit:pending";

  /** Redis 访问工具。 */
  private final RedisUtil redisUtil;

  /** JSON 序列化门面。 */
  private final JsonSerializer jsonSerializer;

  /**
   * 构造审计日志服务。
   *
   * @param redisUtil Redis 访问工具
   * @param jsonSerializer JSON 序列化门面
   */
  public AuditLogService(RedisUtil redisUtil, JsonSerializer jsonSerializer) {
    this.redisUtil = redisUtil;
    this.jsonSerializer = jsonSerializer;
  }

  /**
   * 记录审计事件到缓冲队列。
   *
   * @param actorId 操作者用户 id
   * @param action 动作标识
   * @param result 操作结果
   * @param detailJson 脱敏详情 JSON 对象字符串
   * @param traceId 链路追踪 id
   */
  @Override
  public void record(long actorId, String action, int result, String detailJson, String traceId) {
    try {
      String detail = StringUtils.hasText(detailJson) ? detailJson : null;
      AuditPendingEvent event =
          new AuditPendingEvent(
              traceId, 0, actorId, action, result, detail, OffsetDateTime.now().toString());
      String json = jsonSerializer.serializeToString(event);
      redisUtil.rPush(PENDING_KEY, json);
    } catch (RuntimeException exception) {
      log.error("审计事件写入缓冲失败 actorId={} action={}", actorId, action, exception);
    }
  }
}
