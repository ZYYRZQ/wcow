package com.wcow.platform.feature.user;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;

/**
 * 用户表实体，对应数据库表 {@code users}。
 *
 * <p>字段与 db/V1.0.0.sql 保持一致；不引入 Lombok，使用手写访问器避免额外依赖。
 */
@TableName("users")
public class UserEntity {

  /** 用户 id，自增主键。 */
  @TableId(type = IdType.AUTO)
  private Long id;

  /** 用户名，写入前去空白并统一小写，全局唯一。 */
  private String username;

  /** 邮箱，写入前统一小写，全局唯一。 */
  private String email;

  /** BCrypt 密码哈希。 */
  private String passwordHash;

  /** 创建时间。 */
  private OffsetDateTime created;

  /** 更新时间。 */
  private OffsetDateTime updated;

  /**
   * 获取用户 id。
   *
   * @return 用户 id
   */
  public Long getId() {
    return id;
  }

  /**
   * 设置用户 id。
   *
   * @param id 用户 id
   */
  public void setId(Long id) {
    this.id = id;
  }

  /**
   * 获取用户名。
   *
   * @return 用户名
   */
  public String getUsername() {
    return username;
  }

  /**
   * 设置用户名。
   *
   * @param username 用户名
   */
  public void setUsername(String username) {
    this.username = username;
  }

  /**
   * 获取邮箱。
   *
   * @return 邮箱
   */
  public String getEmail() {
    return email;
  }

  /**
   * 设置邮箱。
   *
   * @param email 邮箱
   */
  public void setEmail(String email) {
    this.email = email;
  }

  /**
   * 获取密码哈希。
   *
   * @return BCrypt 哈希
   */
  public String getPasswordHash() {
    return passwordHash;
  }

  /**
   * 设置密码哈希。
   *
   * @param passwordHash BCrypt 哈希
   */
  public void setPasswordHash(String passwordHash) {
    this.passwordHash = passwordHash;
  }

  /**
   * 获取创建时间。
   *
   * @return 创建时间
   */
  public OffsetDateTime getCreated() {
    return created;
  }

  /**
   * 设置创建时间。
   *
   * @param created 创建时间
   */
  public void setCreated(OffsetDateTime created) {
    this.created = created;
  }

  /**
   * 获取更新时间。
   *
   * @return 更新时间
   */
  public OffsetDateTime getUpdated() {
    return updated;
  }

  /**
   * 设置更新时间。
   *
   * @param updated 更新时间
   */
  public void setUpdated(OffsetDateTime updated) {
    this.updated = updated;
  }
}
