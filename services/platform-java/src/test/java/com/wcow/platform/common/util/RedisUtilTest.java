package com.wcow.platform.common.util;

import java.time.Duration;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/**
 * {@link RedisUtil} 的单元测试。
 *
 * <p>覆盖字符串读写、自增、删除、过期、集合操作与游标扫描，以及底层模板返回 null 时的默认值规则。
 */
class RedisUtilTest {

  /** Redis 字符串操作模板 mock。 */
  private StringRedisTemplate redisTemplate;

  /** Redis 字符串操作 mock。 */
  private ValueOperations<String, String> valueOperations;

  /** Redis 集合操作 mock。 */
  private SetOperations<String, String> setOperations;

  /** 被测 Redis 工具。 */
  private RedisUtil redisUtil;

  /** 初始化公共测试依赖。 */
  @BeforeEach
  @SuppressWarnings("unchecked")
  void setUp() {
    redisTemplate = Mockito.mock(StringRedisTemplate.class);
    valueOperations = Mockito.mock(ValueOperations.class);
    setOperations = Mockito.mock(SetOperations.class);
    Mockito.when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    Mockito.when(redisTemplate.opsForSet()).thenReturn(setOperations);
    redisUtil = new RedisUtil(redisTemplate);
  }

  /** U1：读取不存在的 key 返回 null。 */
  @Test
  void getMissingKeyReturnsNull() {
    Mockito.when(valueOperations.get("missing")).thenReturn(null);
    Assertions.assertNull(redisUtil.get("missing"));
  }

  /** U2：对不存在的 key 自增返回 1。 */
  @Test
  void incrementMissingKeyReturnsOne() {
    Mockito.when(valueOperations.increment("counter")).thenReturn(1L);
    Assertions.assertEquals(1L, redisUtil.increment("counter"));
  }

  /** 底层自增返回 null 时兜底为 0。 */
  @Test
  void incrementNullReturnsZero() {
    Mockito.when(valueOperations.increment("counter")).thenReturn(null);
    Assertions.assertEquals(0L, redisUtil.increment("counter"));
  }

  /** U3：setIfAbsent 对已存在 key 返回 false。 */
  @Test
  void setIfAbsentExistingKeyReturnsFalse() {
    Mockito.when(valueOperations.setIfAbsent("key", "value", Duration.ofSeconds(60)))
        .thenReturn(false);
    Assertions.assertFalse(redisUtil.setIfAbsent("key", "value", Duration.ofSeconds(60)));
  }

  /** setIfAbsent 底层返回 null 时兜底为 false。 */
  @Test
  void setIfAbsentNullReturnsFalse() {
    Mockito.when(valueOperations.setIfAbsent("key", "value", Duration.ofSeconds(60)))
        .thenReturn(null);
    Assertions.assertFalse(redisUtil.setIfAbsent("key", "value", Duration.ofSeconds(60)));
  }

  /** U4：删除不存在的 key 返回 false。 */
  @Test
  void deleteMissingKeyReturnsFalse() {
    Mockito.when(redisTemplate.delete("missing")).thenReturn(false);
    Assertions.assertFalse(redisUtil.delete("missing"));
  }

  /** delete 底层返回 null 时兜底为 false。 */
  @Test
  void deleteNullReturnsFalse() {
    Mockito.when(redisTemplate.delete("missing")).thenReturn(null);
    Assertions.assertFalse(redisUtil.delete("missing"));
  }

  /** hasKey 底层返回 null 时兜底为 false。 */
  @Test
  void hasKeyNullReturnsFalse() {
    Mockito.when(redisTemplate.hasKey("missing")).thenReturn(null);
    Assertions.assertFalse(redisUtil.hasKey("missing"));
  }

  /** U5：按模式匹配到 2 个 key 时逐个删除并返回删除数量。 */
  @Test
  @SuppressWarnings("unchecked")
  void deleteByPatternDeletesMatchedKeys() {
    Cursor<String> cursor = Mockito.mock(Cursor.class);
    Mockito.when(cursor.hasNext()).thenReturn(true, true, false);
    Mockito.when(cursor.next()).thenReturn("wcow:team:members:1:1", "wcow:team:members:1:2");
    Mockito.when(redisTemplate.scan(Mockito.any(ScanOptions.class))).thenReturn(cursor);
    Mockito.when(redisTemplate.delete(Mockito.anyString())).thenReturn(true);

    Assertions.assertEquals(2L, redisUtil.deleteByPattern("wcow:team:members:1:*"));
    Mockito.verify(redisTemplate).delete("wcow:team:members:1:1");
    Mockito.verify(redisTemplate).delete("wcow:team:members:1:2");
  }

  /** U6：scan 无匹配时返回空集合。 */
  @Test
  @SuppressWarnings("unchecked")
  void scanWithoutMatchReturnsEmptySet() {
    Cursor<String> cursor = Mockito.mock(Cursor.class);
    Mockito.when(cursor.hasNext()).thenReturn(false);
    Mockito.when(redisTemplate.scan(Mockito.any(ScanOptions.class))).thenReturn(cursor);

    Assertions.assertTrue(redisUtil.scan("none:*").isEmpty());
  }

  /** 集合操作经模板转发，底层返回 null 时按默认值处理。 */
  @Test
  void setOperationsDelegateAndHandleNull() {
    Mockito.when(setOperations.add("members", "1", "2")).thenReturn(2L);
    Mockito.when(setOperations.isMember("members", "1")).thenReturn(true);
    Mockito.when(setOperations.add("empty", "1")).thenReturn(null);

    Assertions.assertEquals(2L, redisUtil.sAdd("members", "1", "2"));
    Assertions.assertTrue(redisUtil.sIsMember("members", "1"));
    Assertions.assertEquals(0L, redisUtil.sAdd("empty", "1"));
  }

  /** 过期设置经模板转发并保留布尔结果。 */
  @Test
  void expireDelegates() {
    Mockito.when(redisTemplate.expire("key", Duration.ofSeconds(600))).thenReturn(true);
    Assertions.assertTrue(redisUtil.expire("key", Duration.ofSeconds(600)));
  }
}
