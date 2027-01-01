package com.wcow.platform.feature.email.api;

/**
 * 邮箱验证码服务接口。
 *
 * <p>验证码只投递邮箱不响应给前端，Redis 一次性校验。
 */
public interface IEmailCodeService {

  /**
   * 向指定邮箱发送验证码。
   *
   * @param email 邮箱
   * @param scene 验证码场景
   */
  void send(String email, EmailCodeScene scene);

  /**
   * 校验邮箱验证码，校验成功立即删除。
   *
   * @param email 邮箱
   * @param code 验证码
   * @param scene 验证码场景
   * @return true 表示校验通过且本次请求消费成功
   */
  boolean verify(String email, String code, EmailCodeScene scene);
}
