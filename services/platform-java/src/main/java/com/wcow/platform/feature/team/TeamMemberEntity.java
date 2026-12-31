package com.wcow.platform.feature.team;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;

/**
 * 团队成员表实体，对应数据库表 {@code team_members}。
 *
 * <p>表使用 (team_id, user_id) 联合主键，只保存非创建者成员；数据库无单列主键， 这里仅把 teamId 标记为 INPUT 类型的主键元数据以满足 MyBatis-Plus
 * 启动期主键检查，业务代码只使用按条件插入、查询、统计与删除，不调用按主键方法。
 */
@TableName("team_members")
public class TeamMemberEntity {

  /** 团队 id，联合主键之一，仅作为 MyBatis-Plus 主键元数据不参与按主键操作。 */
  @TableId(value = "team_id", type = IdType.INPUT)
  private Long teamId;

  /** 成员用户 id。 */
  private Long userId;

  /** 加入团队时间。 */
  private OffsetDateTime created;

  /**
   * 获取团队 id。
   *
   * @return 团队 id
   */
  public Long getTeamId() {
    return teamId;
  }

  /**
   * 设置团队 id。
   *
   * @param teamId 团队 id
   */
  public void setTeamId(Long teamId) {
    this.teamId = teamId;
  }

  /**
   * 获取成员用户 id。
   *
   * @return 成员用户 id
   */
  public Long getUserId() {
    return userId;
  }

  /**
   * 设置成员用户 id。
   *
   * @param userId 成员用户 id
   */
  public void setUserId(Long userId) {
    this.userId = userId;
  }

  /**
   * 获取加入时间。
   *
   * @return 加入时间
   */
  public OffsetDateTime getCreated() {
    return created;
  }

  /**
   * 设置加入时间。
   *
   * @param created 加入时间
   */
  public void setCreated(OffsetDateTime created) {
    this.created = created;
  }
}
