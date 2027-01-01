package com.wcow.platform.common.util;

import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Set;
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
