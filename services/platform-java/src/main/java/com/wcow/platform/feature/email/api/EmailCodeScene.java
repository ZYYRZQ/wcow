package com.wcow.platform.feature.email.api;

/**
 * 邮箱验证码场景。
 *
 * <p>每个场景使用独立 Redis key 前缀，同一验证码不可跨场景复用。
 */
public enum EmailCodeScene {
  /** 用户注册。 */
  REGISTER,
  /** 忘记或修改密码。 */
  PASSWORD_RESET
}
