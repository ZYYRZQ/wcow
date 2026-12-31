package com.wcow.platform.feature.user.api;

/**
 * 用户服务对外接口。
 *
 * <p>仅暴露跨模块调用方需要的登录密码校验能力，实现由本模块 {@code UserService} 提供。
 */
public interface IUserService {

  /**
   * 校验邮箱与密码并返回用户 id。
   *
   * @param email 邮箱
   * @param password 明文密码
   * @return 用户 id
   */
  long authenticate(String email, String password);
}
