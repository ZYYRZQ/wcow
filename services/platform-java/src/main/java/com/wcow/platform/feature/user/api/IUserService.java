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

  /**
   * 按邮箱查询用户 id。
   *
   * @param email 邮箱，内部去空白转小写
   * @return 用户 id，不存在返回 null
   */
  Long findIdByEmail(String email);

  /**
   * 按用户 id 查询邮箱。
   *
   * @param userId 用户 id
   * @return 邮箱，用户不存在返回 null
   */
  String findEmailById(long userId);

  /**
   * 更新用户密码哈希。
   *
   * @param userId 用户 id
   * @param passwordHash 新密码 BCrypt 哈希
   */
  void updatePassword(long userId, String passwordHash);
}
