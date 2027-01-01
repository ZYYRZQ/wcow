package com.wcow.platform.feature.audit;

import com.wcow.platform.common.serialization.JsonSerializer;
import com.wcow.platform.common.util.RedisUtil;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 审计事件定时消费者。
 *
 * <p>每 5 秒从 Redis LIST {@code wcow:audit:pending} 读取最多 100 条事件写入 {@code audit_logs}；
 * 任一条插入失败保留整批下轮重试，全部处理成功后再裁剪已消费条目。
 */
@Component
public class AuditPendingConsumer {

  private static final Logger log = LoggerFactory.getLogger(AuditPendingConsumer.class);

  /** 审计缓冲 LIST key。 */
  static final String PENDING_KEY = "wcow:audit:pending";

  /** 单批最大消费条数。 */
  static final int BATCH_SIZE = 100;

  /** Redis 访问工具。 */
  private final RedisUtil redisUtil;

  /** JSON 序列化门面。 */
  private final JsonSerializer jsonSerializer;

  /** 审计日志数据访问接口。 */
  private final AuditLogMapper auditLogMapper;

  /**
   * 构造审计事件消费者。
   *
   * @param redisUtil Redis 访问工具
   * @param jsonSerializer JSON 序列化门面
   * @param auditLogMapper 审计日志数据访问接口
   */
  public AuditPendingConsumer(
      RedisUtil redisUtil, JsonSerializer jsonSerializer, AuditLogMapper auditLogMapper) {
    this.redisUtil = redisUtil;
    this.jsonSerializer = jsonSerializer;
    this.auditLogMapper = auditLogMapper;
  }

  /** 定时消费一批审计事件。 */
  @Scheduled(fixedDelay = 5000)
  public void flush() {
    List<String> items;
    try {
      items = redisUtil.lRange(PENDING_KEY, 0, BATCH_SIZE - 1);
    } catch (RuntimeException exception) {
      log.error("审计缓冲读取失败", exception);
      return;
    }
    if (items.isEmpty()) {
      return;
    }
    for (String item : items) {
      AuditPendingEvent event;
      OffsetDateTime created;
      try {
        event = jsonSerializer.deserialize(item, AuditPendingEvent.class);
        if (event == null
            || !StringUtils.hasText(event.traceId())
            || !StringUtils.hasText(event.action())
            || !StringUtils.hasText(event.created())) {
          log.error("审计缓冲事件字段缺失，已跳过");
          continue;
        }
        created = OffsetDateTime.parse(event.created());
      } catch (RuntimeException exception) {
        if (exception instanceof DateTimeParseException) {
          log.error("审计缓冲事件时间格式非法，已跳过", exception);
        } else {
          log.error("审计缓冲事件反序列化失败，已跳过", exception);
        }
        continue;
      }
      AuditLogEntity entity = new AuditLogEntity();
      entity.setTraceId(event.traceId());
      entity.setActorType(event.actorType());
      entity.setActorId(event.actorId());
      entity.setAction(event.action());
      entity.setResult(event.result());
      entity.setDetail(StringUtils.hasText(event.detail()) ? event.detail() : null);
      entity.setCreated(created);
      try {
        auditLogMapper.insert(entity);
      } catch (RuntimeException exception) {
        // 任一条插入失败终止本轮且不裁剪，下轮重试，允许重复写入已成功条目
        log.error("审计事件落库失败，保留缓冲下轮重试 action={}", event.action(), exception);
        return;
      }
    }
    try {
      if (!redisUtil.lTrim(PENDING_KEY, items.size(), -1)) {
        log.error("审计缓冲裁剪返回失败，下轮可能重复消费");
      }
    } catch (RuntimeException exception) {
      log.error("审计缓冲裁剪失败，下轮可能重复消费", exception);
    }
  }
}
