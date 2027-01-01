package com.wcow.platform.feature.audit;

import com.wcow.platform.common.serialization.JsonSerializer;
import com.wcow.platform.common.util.RedisUtil;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

/**
 * {@link AuditPendingConsumer} 的单元测试。
 *
 * <p>覆盖空缓冲、批量落库裁剪、单批上限 100、非法 JSON 跳过、数据库失败保留缓冲与裁剪失败处理。
 */
class AuditPendingConsumerTest {

  /** Redis 工具 mock。 */
  private RedisUtil redisUtil;

  /** JSON 序列化门面。 */
  private JsonSerializer jsonSerializer;

  /** 审计日志 Mapper mock。 */
  private AuditLogMapper auditLogMapper;

  /** 被测消费者。 */
  private AuditPendingConsumer consumer;

  /** 初始化公共测试依赖。 */
  @BeforeEach
  void setUp() {
    redisUtil = Mockito.mock(RedisUtil.class);
    jsonSerializer = JsonSerializer.create(JsonSerializer.defaultMapper());
    auditLogMapper = Mockito.mock(AuditLogMapper.class);
    Mockito.when(auditLogMapper.insert(Mockito.any(AuditLogEntity.class))).thenReturn(1);
    consumer = new AuditPendingConsumer(redisUtil, jsonSerializer, auditLogMapper);
  }

  /**
   * 构造合法审计事件 JSON。
   *
   * @param index 序号
   * @return 事件 JSON
   */
  private String eventJson(int index) {
    AuditPendingEvent event =
        new AuditPendingEvent(
            "trace-" + index,
            0,
            index,
            "auth.login",
            0,
            "{\"email\":\"a@b.com\"}",
            OffsetDateTime.now().toString());
    return jsonSerializer.serializeToString(event);
  }

  /** T3：LIST 为空时不插入 DB 不裁剪。 */
  @Test
  void flushEmptyListDoesNothing() {
    Mockito.when(redisUtil.lRange("wcow:audit:pending", 0, 99)).thenReturn(List.of());
    consumer.flush();
    Mockito.verifyNoInteractions(auditLogMapper);
    Mockito.verify(redisUtil, Mockito.never())
        .lTrim(Mockito.anyString(), Mockito.anyLong(), Mockito.anyLong());
  }

  /** T4：3 条合法事件全部落库并裁剪缓冲。 */
  @Test
  void flushInsertsAllEventsAndTrims() {
    Mockito.when(redisUtil.lRange("wcow:audit:pending", 0, 99))
        .thenReturn(List.of(eventJson(1), eventJson(2), eventJson(3)));
    consumer.flush();
    ArgumentCaptor<AuditLogEntity> captor = ArgumentCaptor.forClass(AuditLogEntity.class);
    Mockito.verify(auditLogMapper, Mockito.times(3)).insert(captor.capture());
    Assertions.assertEquals(3, captor.getAllValues().size());
    Assertions.assertEquals("auth.login", captor.getAllValues().get(0).getAction());
    Assertions.assertEquals(0, captor.getAllValues().get(0).getActorType());
    Mockito.verify(redisUtil).lTrim("wcow:audit:pending", 3, -1);
  }

  /** T5：一批 120 条时单轮仅取前 100 条并裁剪 100 条。 */
  @Test
  void flushConsumesAtMostOneBatch() {
    List<String> batch =
        java.util.stream.IntStream.rangeClosed(1, 100).mapToObj(this::eventJson).toList();
    Mockito.when(redisUtil.lRange("wcow:audit:pending", 0, 99)).thenReturn(batch);
    consumer.flush();
    Mockito.verify(redisUtil).lRange("wcow:audit:pending", 0, 99);
    Mockito.verify(auditLogMapper, Mockito.times(100)).insert(Mockito.any(AuditLogEntity.class));
    Mockito.verify(redisUtil).lTrim("wcow:audit:pending", 100, -1);
  }

  /** T6：含 1 条非法 JSON 时跳过该条，其余落库并裁剪整批。 */
  @Test
  void flushSkipsInvalidJson() {
    Mockito.when(redisUtil.lRange("wcow:audit:pending", 0, 99))
        .thenReturn(List.of(eventJson(1), "not-json", eventJson(2)));
    consumer.flush();
    Mockito.verify(auditLogMapper, Mockito.times(2)).insert(Mockito.any(AuditLogEntity.class));
    Mockito.verify(redisUtil).lTrim("wcow:audit:pending", 3, -1);
  }

  /** T7：数据库插入异常时不裁剪，下轮重试。 */
  @Test
  void flushKeepsBufferWhenInsertFails() {
    Mockito.when(redisUtil.lRange("wcow:audit:pending", 0, 99))
        .thenReturn(List.of(eventJson(1), eventJson(2)));
    Mockito.when(auditLogMapper.insert(Mockito.any(AuditLogEntity.class)))
        .thenReturn(1)
        .thenThrow(new RuntimeException("db down"));
    consumer.flush();
    Mockito.verify(auditLogMapper, Mockito.times(2)).insert(Mockito.any(AuditLogEntity.class));
    Mockito.verify(redisUtil, Mockito.never())
        .lTrim(Mockito.anyString(), Mockito.anyLong(), Mockito.anyLong());
  }

  /** T8：裁剪失败不抛出，记录日志，下轮可能重复写入。 */
  @Test
  void flushHandlesTrimFailure() {
    Mockito.when(redisUtil.lRange("wcow:audit:pending", 0, 99)).thenReturn(List.of(eventJson(1)));
    Mockito.when(redisUtil.lTrim("wcow:audit:pending", 1, -1))
        .thenThrow(new RuntimeException("trim failed"));
    Assertions.assertDoesNotThrow(consumer::flush);
    Mockito.verify(auditLogMapper).insert(Mockito.any(AuditLogEntity.class));
  }
}
