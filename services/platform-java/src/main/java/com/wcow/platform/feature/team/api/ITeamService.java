package com.wcow.platform.feature.team.api;

import java.util.List;

/**
 * 团队服务对外接口。
 *
 * <p>仅暴露跨模块调用方需要的成员身份判定与用户所属团队 id 查询能力，实现由本模块 {@code TeamService} 提供。
 */
public interface ITeamService {

  /**
   * 判断用户是否为团队成员（含创建者）。
   *
   * @param teamId 团队 id
   * @param userId 用户 id
   * @return true 表示是成员
   */
  boolean isMember(long teamId, long userId);

  /**
   * 查询用户作为创建者或成员所属的全部团队 id。
   *
   * @param userId 用户 id
   * @return 团队 id 列表
   */
  List<Long> listTeamIdsByUser(long userId);
}
