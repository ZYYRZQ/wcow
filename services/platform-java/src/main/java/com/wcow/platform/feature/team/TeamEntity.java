package com.wcow.platform.feature.team;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;

/**
 * 团队表实体，对应数据库表 {@code teams}。
 *
 * <p>{@code creatorId} 为创建者用户 id，创建后固定不可变更；创建者不写入 team_members 表。
 */
@TableName("teams")
public class TeamEntity {

  /** 团队 id，自增主键。 */
  @TableId(type = IdType.AUTO)
  private Long id;

  /** 团队名称。 */
  private String name;

  /** 创建者用户 id。 */
  private Long creatorId;

  /** 创建时间。 */
  private OffsetDateTime created;

  /** 更新时间。 */
  private OffsetDateTime updated;

  /**
   * 获取团队 id。
   *
   * @return 团队 id
   */
  public Long getId() {
    return id;
  }

  /**
   * 设置团队 id。
   *
   * @param id 团队 id
   */
  public void setId(Long id) {
    this.id = id;
  }

  /**
   * 获取团队名称。
   *
   * @return 团队名称
   */
  public String getName() {
    return name;
  }

  /**
   * 设置团队名称。
   *
   * @param name 团队名称
   */
  public void setName(String name) {
    this.name = name;
  }

  /**
   * 获取创建者用户 id。
   *
   * @return 创建者用户 id
   */
  public Long getCreatorId() {
    return creatorId;
  }

  /**
   * 设置创建者用户 id。
   *
   * @param creatorId 创建者用户 id
   */
  public void setCreatorId(Long creatorId) {
    this.creatorId = creatorId;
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
