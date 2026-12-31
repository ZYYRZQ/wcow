package com.wcow.platform.feature.project;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;

/**
 * 项目表实体，对应数据库表 {@code projects}。
 *
 * <p>{@code repoUrl} 允许为空表示本地仓库项目；非空值在数据库全局唯一。
 */
@TableName("projects")
public class ProjectEntity {

  /** 项目 id，自增主键。 */
  @TableId(type = IdType.AUTO)
  private Long id;

  /** 所属团队 id。 */
  private Long teamId;

  /** 项目名称。 */
  private String name;

  /** 仓库地址，可为 null。 */
  private String repoUrl;

  /** 创建时间。 */
  private OffsetDateTime created;

  /** 更新时间。 */
  private OffsetDateTime updated;

  /**
   * 获取项目 id。
   *
   * @return 项目 id
   */
  public Long getId() {
    return id;
  }

  /**
   * 设置项目 id。
   *
   * @param id 项目 id
   */
  public void setId(Long id) {
    this.id = id;
  }

  /**
   * 获取所属团队 id。
   *
   * @return 团队 id
   */
  public Long getTeamId() {
    return teamId;
  }

  /**
   * 设置所属团队 id。
   *
   * @param teamId 团队 id
   */
  public void setTeamId(Long teamId) {
    this.teamId = teamId;
  }

  /**
   * 获取项目名称。
   *
   * @return 项目名称
   */
  public String getName() {
    return name;
  }

  /**
   * 设置项目名称。
   *
   * @param name 项目名称
   */
  public void setName(String name) {
    this.name = name;
  }

  /**
   * 获取仓库地址。
   *
   * @return 仓库地址或 null
   */
  public String getRepoUrl() {
    return repoUrl;
  }

  /**
   * 设置仓库地址。
   *
   * @param repoUrl 仓库地址
   */
  public void setRepoUrl(String repoUrl) {
    this.repoUrl = repoUrl;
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
