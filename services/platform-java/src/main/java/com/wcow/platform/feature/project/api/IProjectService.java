package com.wcow.platform.feature.project.api;

/**
 * 项目服务对外接口。
 *
 * <p>仅暴露跨模块调用方需要的按团队清理项目能力，实现由本模块 {@code ProjectService} 提供。
 */
public interface IProjectService {

  /**
   * 按团队 id 清理该团队下全部项目及其关联密钥与任务。
   *
   * @param teamId 团队 id
   */
  void deleteByTeamId(long teamId);
}
