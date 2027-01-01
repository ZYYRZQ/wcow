package com.wcow.platform.common.util;

import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Redis 访问统一工具。
 *
 * <p>生产代码唯一允许依赖 Redis 客户端的入口，封装字符串读写、自增、删除、过期、集合与游标扫描操作；底层返回 null 时按方法语义兜底为 false 或 0。
 */
@Component
public class RedisUtil {

  /** 游标扫描单次数量提示。 */
  private static final long SCAN_COUNT = 100;

  /** Redis 字符串操作模板。 */
  private final StringRedisTemplate redisTemplate;

  /**
   * 构造 Redis 工具。
   *
   * @param redisTemplate Redis 字符串操作模板
   */
  public RedisUtil(StringRedisTemplate redisTemplate) {
    this.redisTemplate = redisTemplate;
  }

  /**
   * 判断 key 是否存在。
   *
   * @param key Redis key
   * @return true 表示存在，底层返回 null 时兜底为 false
   */
  public boolean hasKey(String key) {
    return Boolean.TRUE.equals(redisTemplate.hasKey(key));
  }

  /**
   * 读取字符串值。
   *
   * @param key Redis key
   * @return 字符串值，key 不存在时返回 null
   */
  public String get(String key) {
    return redisTemplate.opsForValue().get(key);
  }

  /**
   * 写入字符串值，不设置 TTL。
   *
   * @param key Redis key
   * @param value 字符串值
   */
  public void set(String key, String value) {
    redisTemplate.opsForValue().set(key, value);
  }

  /**
   * 写入字符串值并设置 TTL。
   *
   * @param key Redis key
   * @param value 字符串值
   * @param ttl 有效期
   */
  public void set(String key, String value, Duration ttl) {
    redisTemplate.opsForValue().set(key, value, ttl);
  }

  /**
   * key 不存在时写入并设置 TTL。
   *
   * @param key Redis key
   * @param value 字符串值
   * @param ttl 有效期
   * @return true 表示写入成功，底层返回 null 时兜底为 false
   */
  public boolean setIfAbsent(String key, String value, Duration ttl) {
    return Boolean.TRUE.equals(redisTemplate.opsForValue().setIfAbsent(key, value, ttl));
  }

  /**
   * 对 key 的整数值自增 1。
   *
   * @param key Redis key
   * @return 自增后的值，底层返回 null 时兜底为 0
   */
  public long increment(String key) {
    Long value = redisTemplate.opsForValue().increment(key);
    return value == null ? 0L : value;
  }

  /**
   * 删除 key。
   *
   * @param key Redis key
   * @return true 表示删除成功，底层返回 null 时兜底为 false
   */
  public boolean delete(String key) {
    return Boolean.TRUE.equals(redisTemplate.delete(key));
  }

  /**
   * 设置 key 的过期时间。
   *
   * @param key Redis key
   * @param ttl 有效期
   * @return true 表示设置成功，底层返回 null 时兜底为 false
   */
  public boolean expire(String key, Duration ttl) {
    return Boolean.TRUE.equals(redisTemplate.expire(key, ttl));
  }

  /**
   * 向集合添加一个或多个成员。
   *
   * @param key Redis key
   * @param values 成员值
   * @return 实际新增的成员数量，底层返回 null 时兜底为 0
   */
  public long sAdd(String key, String... values) {
    Long added = redisTemplate.opsForSet().add(key, values);
    return added == null ? 0L : added;
  }

  /**
   * 判断成员是否在集合中。
   *
   * @param key Redis key
   * @param value 成员值
   * @return true 表示是集合成员
   */
  public boolean sIsMember(String key, String value) {
    return Boolean.TRUE.equals(redisTemplate.opsForSet().isMember(key, value));
  }

  /**
   * 获取 key 的剩余有效期秒数。
   *
   * @param key Redis key
   * @return 剩余秒数，key 不存在返回 -2，底层返回 null 时兜底 -2
   */
  public long getExpireSeconds(String key) {
    Long expire = redisTemplate.getExpire(key, TimeUnit.SECONDS);
    return expire == null ? -2L : expire;
  }

  /**
   * 向列表右端追加一个元素。
   *
   * @param key Redis key
   * @param value 元素值
   * @return 追加后的列表长度，底层返回 null 时兜底 0
   */
  public long rPush(String key, String value) {
    Long size = redisTemplate.opsForList().rightPush(key, value);
    return size == null ? 0L : size;
  }

  /**
   * 读取列表指定区间元素。
   *
   * @param key Redis key
   * @param start 起始下标，从 0 开始
   * @param end 结束下标，包含端点，-1 表示末尾
   * @return 元素列表，底层返回 null 时兜底空列表
   */
  public List<String> lRange(String key, long start, long end) {
    List<String> values = redisTemplate.opsForList().range(key, start, end);
    return values == null ? List.of() : values;
  }

  /**
   * 裁剪列表只保留指定区间元素。
   *
   * @param key Redis key
   * @param start 保留起始下标
   * @param end 保留结束下标，-1 表示末尾
   * @return true 表示裁剪调用完成
   */
  public boolean lTrim(String key, long start, long end) {
    redisTemplate.opsForList().trim(key, start, end);
    return true;
  }

  /**
   * 按通配模式游标扫描全部匹配 key。
   *
   * @param pattern 匹配模式
   * @return 匹配的 key 集合，无匹配时返回空集合
   */
  public Set<String> scan(String pattern) {
    Set<String> keys = new LinkedHashSet<>();
    try (Cursor<String> cursor =
        redisTemplate.scan(ScanOptions.scanOptions().match(pattern).count(SCAN_COUNT).build())) {
      while (cursor.hasNext()) {
        keys.add(cursor.next());
      }
    }
    return keys;
  }

  /**
   * 按通配模式扫描并逐个删除匹配 key。
   *
   * @param pattern 匹配模式
   * @return 实际删除的 key 数量
   */
  public long deleteByPattern(String pattern) {
    long deleted = 0;
    for (String key : scan(pattern)) {
      if (delete(key)) {
        deleted++;
      }
    }
    return deleted;
  }
}
