package com.wcow.platform.common.serialization;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * {@link JsonSerializer} 的单元测试。
 *
 * <p>覆盖统一配置下的 Long 字符串化输出、未知字段忽略、未知枚举转 null、非法 JSON 异常与空入参返回 null。
 */
class JsonSerializerTest {

  /** 使用统一默认配置构造的被测序列化器。 */
  private final JsonSerializer serializer = JsonSerializer.create(JsonSerializer.defaultMapper());

  /** U7：序列化含 Long 与 long 字段的记录时数值输出为字符串。 */
  @Test
  void serializeLongAsString() {
    Assertions.assertEquals(
        "{\"id\":\"123\",\"count\":\"7\"}", serializer.serializeToString(new LongHolder(123L, 7L)));
  }

  /** U8：反序列化时忽略未知字段。 */
  @Test
  void deserializeIgnoresUnknownFields() {
    User user = serializer.deserialize("{\"name\":\"alice\",\"extra\":1}", User.class);
    Assertions.assertNotNull(user);
    Assertions.assertEquals("alice", user.name());
  }

  /** U9：非法 JSON 反序列化抛出 JsonSerializationException。 */
  @Test
  void deserializeInvalidJsonThrowsException() {
    Assertions.assertThrows(
        JsonSerializationException.class, () -> serializer.deserialize("{bad", User.class));
  }

  /** U10：null 与空串反序列化返回 null。 */
  @Test
  void deserializeNullOrEmptyReturnsNull() {
    Assertions.assertNull(serializer.deserialize((String) null, User.class));
    Assertions.assertNull(serializer.deserialize("", User.class));
    Assertions.assertNull(serializer.deserialize((byte[]) null, User.class));
    Assertions.assertNull(serializer.deserialize(new byte[0], User.class));
  }

  /** 未知枚举值反序列化为 null。 */
  @Test
  void deserializeUnknownEnumValueAsNull() {
    Colored colored = serializer.deserialize("{\"color\":\"GREEN\"}", Colored.class);
    Assertions.assertNotNull(colored);
    Assertions.assertNull(colored.color());
  }

  /** 测试用长整型载体。 */
  record LongHolder(Long id, long count) {}

  /** 测试用用户载体。 */
  record User(String name) {}

  /** 测试用颜色枚举。 */
  enum Color {
    RED,
    BLUE
  }

  /** 测试用枚举载体。 */
  record Colored(Color color) {}
}
