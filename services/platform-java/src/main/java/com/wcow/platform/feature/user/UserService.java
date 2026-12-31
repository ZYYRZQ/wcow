package com.wcow.platform.feature.user;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.common.util.BcryptUtil;
import com.wcow.platform.feature.user.api.IUserService;
import com.wcow.platform.feature.user.dto.UserCreateDto;
import com.wcow.platform.feature.user.dto.UserDto;
import java.time.OffsetDateTime;
import java.util.Locale;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 用户业务服务。
 *
 * <p>负责注册与登录密码校验：注册时邮箱与显示名称统一去空白并转小写，密码使用 BCrypt 哈希后入库； 唯一约束冲突转换为 409 CONFLICT，登录凭据错误转换为 401
 * UNAUTHENTICATED。
 */
@Service
public class UserService implements IUserService {

  /** 用户数据访问接口。 */
  private final UserMapper userMapper;

  /**
   * 构造用户服务。
   *
   * @param userMapper 用户数据访问接口
   */
  public UserService(UserMapper userMapper) {
    this.userMapper = userMapper;
  }

  /**
   * 注册新用户。
   *
   * @param request 注册请求
   * @return 新用户响应载体
   */
  public UserDto create(UserCreateDto request) {
    String email = normalize(request.email());
    String username = normalize(request.displayName());
    if (!StringUtils.hasText(email) || !StringUtils.hasText(username)) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "参数非法");
    }
    String passwordHash;
    try {
      passwordHash = BcryptUtil.encode(request.password());
    } catch (IllegalArgumentException exception) {
      // 密码 UTF-8 字节数超过 72 时 BCrypt 拒绝计算，统一映射为 400
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "密码长度非法");
    }
    OffsetDateTime now = OffsetDateTime.now();
    UserEntity entity = new UserEntity();
    entity.setUsername(username);
    entity.setEmail(email);
    entity.setPasswordHash(passwordHash);
    entity.setCreated(now);
    entity.setUpdated(now);
    try {
      userMapper.insert(entity);
    } catch (DuplicateKeyException exception) {
      // 邮箱或用户名唯一约束冲突（PG 23505）统一映射为 409
      throw new PlatformException(ErrorCode.CONFLICT, "邮箱或用户名已存在");
    }
    return new UserDto(
        String.valueOf(entity.getId()),
        entity.getEmail(),
        entity.getUsername(),
        entity.getCreated().toString());
  }

  /**
   * 校验邮箱与密码并返回用户 id。
   *
   * @param email 邮箱
   * @param password 明文密码
   * @return 用户 id
   */
  @Override
  public long authenticate(String email, String password) {
    String normalizedEmail = normalize(email);
    UserEntity user =
        userMapper.selectOne(
            new LambdaQueryWrapper<UserEntity>().eq(UserEntity::getEmail, normalizedEmail));
    if (user == null || !BcryptUtil.matches(password, user.getPasswordHash())) {
      throw new PlatformException(ErrorCode.UNAUTHENTICATED, "邮箱或密码错误");
    }
    return user.getId();
  }

  /**
   * 去空白并统一小写。
   *
   * @param value 原始字符串
   * @return 规范化后的字符串，null 返回 null
   */
  private static String normalize(String value) {
    if (value == null) {
      return null;
    }
    return value.strip().toLowerCase(Locale.ROOT);
  }
}
