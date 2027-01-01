package com.wcow.platform.common.serialization;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.cfg.EnumFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.ser.std.ToStringSerializer;

/**
 * 通用 JSON 序列化门面。
 *
 * <p>统一 HTTP 与中间件的 JSON 规则：忽略未知字段、浮点转 BigDecimal、未知枚举转 null、空 Bean 不失败、日期不写时间戳， Long 与 long
 * 统一输出为字符串；只输出业务 JSON，读取对象时必须指定目标类型。
 */
public final class JsonSerializer {

  /** 底层 ObjectMapper，来自全局唯一 Bean 或统一默认配置。 */
  private final ObjectMapper mapper;

  /**
   * 构造序列化器。
   *
   * @param mapper 底层 ObjectMapper
   */
  private JsonSerializer(ObjectMapper mapper) {
    this.mapper = mapper;
  }

  /**
   * 创建统一配置的全局 ObjectMapper。
   *
   * @return 统一配置的 JsonMapper
   */
  public static ObjectMapper defaultMapper() {
    JsonMapper.Builder builder = JsonMapper.builder();
    customize(builder);
    return builder.build();
  }

  /**
   * 将统一规则应用到 JsonMapper 构造器。
   *
   * @param builder JsonMapper 构造器
   */
  public static void customize(JsonMapper.Builder builder) {
    builder
        .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
        .configure(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, true)
        .configure(EnumFeature.READ_UNKNOWN_ENUM_VALUES_AS_NULL, true)
        .configure(SerializationFeature.FAIL_ON_EMPTY_BEANS, false)
        .configure(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS, false)
        .addModule(createModule());
  }

  /**
   * 复用已有 ObjectMapper 创建序列化器。
   *
   * @param mapper 已有 ObjectMapper
   * @return 序列化器
   */
  public static JsonSerializer create(ObjectMapper mapper) {
    return new JsonSerializer(Objects.requireNonNull(mapper, "mapper must not be null"));
  }

  /**
   * 序列化为 JSON 字节。
   *
   * @param value 待序列化对象
   * @return JSON 字节，入参为 null 时返回 null
   * @throws JsonSerializationException 序列化失败
   */
  public byte[] serialize(Object value) {
    if (value == null) {
      return null;
    }
    try {
      return mapper.writeValueAsBytes(value);
    } catch (RuntimeException exception) {
      throw new JsonSerializationException("Unable to serialize JSON", exception);
    }
  }

  /**
   * 序列化为 JSON 字符串。
   *
   * @param value 待序列化对象
   * @return JSON 字符串，入参为 null 时返回 null
   * @throws JsonSerializationException 序列化失败
   */
  public String serializeToString(Object value) {
    byte[] bytes = serialize(value);
    return bytes == null ? null : new String(bytes, StandardCharsets.UTF_8);
  }

  /**
   * 反序列化为指定类型。
   *
   * @param bytes JSON 字节
   * @param type 目标类型
   * @param <T> 目标类型
   * @return 反序列化结果，入参为 null 或空数组时返回 null
   * @throws JsonSerializationException 反序列化失败
   */
  public <T> T deserialize(byte[] bytes, Class<T> type) {
    Objects.requireNonNull(type, "type must not be null");
    if (bytes == null || bytes.length == 0) {
      return null;
    }
    try {
      return mapper.readValue(bytes, type);
    } catch (RuntimeException exception) {
      throw new JsonSerializationException(
          "Unable to deserialize JSON as " + type.getName(), exception);
    }
  }

  /**
   * 从 JSON 字符串反序列化为指定类型。
   *
   * @param json JSON 字符串
   * @param type 目标类型
   * @param <T> 目标类型
   * @return 反序列化结果，入参为 null 或空串时返回 null
   * @throws JsonSerializationException 反序列化失败
   */
  public <T> T deserialize(String json, Class<T> type) {
    if (json == null || json.isEmpty()) {
      return null;
    }
    return deserialize(json.getBytes(StandardCharsets.UTF_8), type);
  }

  /**
   * 构造统一注册模块，Long 与 long 统一输出为字符串避免前端精度丢失。
   *
   * @return 模块实例
   */
  private static SimpleModule createModule() {
    return new SimpleModule("wcow-json-serializer")
        .addSerializer(Long.class, ToStringSerializer.instance)
        .addSerializer(Long.TYPE, ToStringSerializer.instance);
  }
}
