package com.wcow.platform.common.util;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * {@link BcryptUtil} 的单元测试。
 *
 * <p>覆盖空明文、超过 72 字节拒绝、非法 hash 格式返回 false 与正常加解密校验。
 */
class BcryptUtilTest {

  /** U7：空串与 73 字节明文编码抛出 IllegalArgumentException。 */
  @Test
  void encodeRejectsEmptyAndOversizedInput() {
    Assertions.assertThrows(IllegalArgumentException.class, () -> BcryptUtil.encode(""));
    String oversized = "a".repeat(73);
    Assertions.assertThrows(IllegalArgumentException.class, () -> BcryptUtil.encode(oversized));
  }

  /** U8：非法 hash 格式匹配返回 false 且不抛异常。 */
  @Test
  void matchesRejectsInvalidHashFormat() {
    Assertions.assertFalse(BcryptUtil.matches("password1", "not-a-hash"));
    Assertions.assertFalse(BcryptUtil.matches("password1", null));
    Assertions.assertFalse(BcryptUtil.matches("", BcryptUtil.encode("password1")));
  }

  /** 正常编码后匹配成功且不同盐产生不同 hash。 */
  @Test
  void encodeAndMatchesWork() {
    String first = BcryptUtil.encode("password1");
    String second = BcryptUtil.encode("password1");
    Assertions.assertNotEquals(first, second);
    Assertions.assertTrue(BcryptUtil.matches("password1", first));
    Assertions.assertFalse(BcryptUtil.matches("password2", first));
  }
}
