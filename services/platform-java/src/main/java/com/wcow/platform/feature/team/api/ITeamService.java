package com.wcow.platform.feature.team.api;

/**
 * 团队服务对外接口。
 *
 * <p>仅暴露跨模块调用方需要的成员身份判定能力，实现由本模块 {@code TeamService} 提供。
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
}
