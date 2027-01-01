package com.wcow.platform.feature.audit;

import com.wcow.platform.common.serialization.JsonSerializer;
import com.wcow.platform.common.util.RedisUtil;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

/**
 * {@link AuditLogService} 的单元测试。
 *
 * <p>覆盖合法事件追加到 Redis 缓冲与 rPush 异常被吞掉不抛出。
 */
class AuditLogServiceTest {

  /** Redis 工具 mock。 */
  private RedisUtil redisUtil;

  /** JSON 序列化门面。 */
  private JsonSerializer jsonSerializer;

  /** 被测审计日志服务。 */
  private AuditLogService service;

  /** 初始化公共测试依赖。 */
  @BeforeEach
  void setUp() {
    redisUtil = Mockito.mock(RedisUtil.class);
    jsonSerializer = JsonSerializer.create(JsonSerializer.defaultMapper());
    service = new AuditLogService(redisUtil, jsonSerializer);
  }

  /** T1：合法事件追加到 wcow:audit:pending 末尾，字段完整且 actorType 固定 0。 */
  @Test
  void recordAppendsEventToPendingList() {
    service.record(5L, "auth.login", 0, "{\"email\":\"a@b.com\"}", "trace-1");
    ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
    ArgumentCaptor<String> valueCaptor = ArgumentCaptor.forClass(String.class);
    Mockito.verify(redisUtil).rPush(keyCaptor.capture(), valueCaptor.capture());
    Assertions.assertEquals("wcow:audit:pending", keyCaptor.getValue());
    AuditPendingEvent event =
        jsonSerializer.deserialize(valueCaptor.getValue(), AuditPendingEvent.class);
    Assertions.assertEquals("trace-1", event.traceId());
    Assertions.assertEquals(0, event.actorType());
    Assertions.assertEquals(5L, event.actorId());
    Assertions.assertEquals("auth.login", event.action());
    Assertions.assertEquals(0, event.result());
    Assertions.assertEquals("{\"email\":\"a@b.com\"}", event.detail());
    Assertions.assertNotNull(event.created());
  }

  /** T2：rPush 抛异常时不抛出，仅记录日志。 */
  @Test
  void recordSwallowsRedisFailure() {
    Mockito.doThrow(new RuntimeException("redis down"))
        .when(redisUtil)
        .rPush(Mockito.anyString(), Mockito.anyString());
    Assertions.assertDoesNotThrow(() -> service.record(5L, "auth.login", 0, null, "trace-1"));
    Mockito.verify(redisUtil).rPush(Mockito.eq("wcow:audit:pending"), Mockito.anyString());
  }
}
