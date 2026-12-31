package com.wcow.platform.feature.project;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 项目表数据访问接口。
 *
 * <p>除 MyBatis-Plus BaseMapper 基础能力外，提供按项目 id 删除密钥与任务的语句，用于项目删除与团队级联删除； 删除顺序遵循 db/README.md：secrets
 * → tasks → projects，audit_logs 与 events 保留。
 */
@Mapper
public interface ProjectMapper extends BaseMapper<ProjectEntity> {

  /**
   * 按项目 id 删除关联密钥。
   *
   * @param projectId 项目 id
   * @return 删除行数
   */
  @Delete("DELETE FROM secrets WHERE project_id = #{projectId}")
  int deleteSecretsByProjectId(@Param("projectId") long projectId);

  /**
   * 按项目 id 删除关联任务。
   *
   * @param projectId 项目 id
   * @return 删除行数
   */
  @Delete("DELETE FROM tasks WHERE project_id = #{projectId}")
  int deleteTasksByProjectId(@Param("projectId") long projectId);
}
