package com.wcow.platform.feature.project;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wcow.platform.common.dto.PageDto;
import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.feature.project.api.IProjectService;
import com.wcow.platform.feature.project.dto.ProjectCreateDto;
import com.wcow.platform.feature.project.dto.ProjectDto;
import com.wcow.platform.feature.project.dto.ProjectUpdateDto;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * 项目业务服务。
 *
 * <p>成员身份判定由控制器通过团队服务接口完成；仓库地址非空值全局唯一，重复返回 409； 删除项目在事务内按 secrets → tasks → projects
 * 顺序清理，audit_logs 与 events 保留。
 */
@Service
public class ProjectService implements IProjectService {

  /** 项目数据访问接口。 */
  private final ProjectMapper projectMapper;

  /**
   * 构造项目服务。
   *
   * @param projectMapper 项目数据访问接口
   */
  public ProjectService(ProjectMapper projectMapper) {
    this.projectMapper = projectMapper;
  }

  /**
   * 创建项目。
   *
   * @param userId 当前用户 id
   * @param request 创建项目请求
   * @return 新项目响应载体
   */
  public ProjectDto create(long userId, ProjectCreateDto request) {
    long teamId = parseId(request.teamId());
    String name = requireText(request.name(), "项目名称不能为空");
    String repoUrl = normalizeRepoUrl(request.repoUrl());
    OffsetDateTime now = OffsetDateTime.now();
    ProjectEntity entity = new ProjectEntity();
    entity.setTeamId(teamId);
    entity.setName(name);
    entity.setRepoUrl(repoUrl);
    entity.setCreated(now);
    entity.setUpdated(now);
    try {
      projectMapper.insert(entity);
    } catch (DuplicateKeyException exception) {
      // repo_url 非空值全局唯一冲突统一映射为 409
      throw new PlatformException(ErrorCode.CONFLICT, "仓库地址已存在");
    }
    return toDto(entity);
  }

  /**
   * 分页查询当前用户所属团队的项目。
   *
   * @param userId 当前用户 id
   * @param page 页码，最小 1
   * @param size 每页条数，1 到 100
   * @param sort 排序参数，仅允许 name / -name
   * @return 项目分页结果
   */
  public PageDto<ProjectDto> pageMyProjects(long userId, int page, int size, String sort) {
    validatePage(page, size);
    boolean descending = resolveDescending(sort);
    QueryWrapper<ProjectEntity> wrapper = new QueryWrapper<>();
    String subQuery =
        "SELECT id FROM teams WHERE creator_id = "
            + userId
            + " UNION SELECT team_id FROM team_members WHERE user_id = "
            + userId;
    wrapper.inSql("team_id", subQuery);
    if (descending) {
      wrapper.orderByDesc("name");
    } else {
      wrapper.orderByAsc("name");
    }
    Page<ProjectEntity> result = projectMapper.selectPage(new Page<>(page, size), wrapper);
    List<ProjectDto> list = result.getRecords().stream().map(this::toDto).toList();
    return new PageDto<>(
        String.valueOf(result.getTotal()), String.valueOf(result.getPages()), list);
  }

  /**
   * 查询单个项目。
   *
   * @param userId 当前用户 id
   * @param projectId 项目 id
   * @return 项目响应载体
   */
  public ProjectDto get(long userId, long projectId) {
    return toDto(requireProject(projectId));
  }

  /**
   * 局部更新项目名称与仓库地址。
   *
   * @param userId 当前用户 id
   * @param projectId 项目 id
   * @param request 更新请求
   * @return 更新后的项目响应载体
   */
  public ProjectDto update(long userId, long projectId, ProjectUpdateDto request) {
    ProjectEntity entity = requireProject(projectId);
    if (request.name() != null) {
      entity.setName(requireText(request.name(), "项目名称不能为空"));
    }
    if (request.repoUrl() != null) {
      // 空串表示清空仓库地址，其余值去空白后必须非空且不超过 512 字符
      entity.setRepoUrl(normalizeRepoUrl(request.repoUrl()));
    }
    entity.setUpdated(OffsetDateTime.now());
    try {
      projectMapper.updateById(entity);
    } catch (DuplicateKeyException exception) {
      throw new PlatformException(ErrorCode.CONFLICT, "仓库地址已存在");
    }
    return toDto(entity);
  }

  /**
   * 删除项目，事务内按 secrets → tasks → projects 顺序清理。
   *
   * @param userId 当前用户 id
   * @param projectId 项目 id
   */
  @Transactional
  public void delete(long userId, long projectId) {
    requireProject(projectId);
    projectMapper.deleteSecretsByProjectId(projectId);
    projectMapper.deleteTasksByProjectId(projectId);
    projectMapper.deleteById(projectId);
  }

  /**
   * 查询项目所属团队 id，供控制器执行成员身份判定。
   *
   * @param projectId 项目 id
   * @return 团队 id
   */
  public long teamIdOf(long projectId) {
    return requireProject(projectId).getTeamId();
  }

  /**
   * 按团队 id 清理该团队下全部项目及其关联密钥与任务。
   *
   * @param teamId 团队 id
   */
  @Override
  @Transactional
  public void deleteByTeamId(long teamId) {
    List<ProjectEntity> projects =
        projectMapper.selectList(
            new LambdaQueryWrapper<ProjectEntity>().eq(ProjectEntity::getTeamId, teamId));
    for (ProjectEntity project : projects) {
      projectMapper.deleteSecretsByProjectId(project.getId());
      projectMapper.deleteTasksByProjectId(project.getId());
      projectMapper.deleteById(project.getId());
    }
  }

  /**
   * 查询项目并校验存在性。
   *
   * @param projectId 项目 id
   * @return 项目实体
   */
  private ProjectEntity requireProject(long projectId) {
    ProjectEntity entity = projectMapper.selectById(projectId);
    if (entity == null) {
      throw new PlatformException(ErrorCode.NOT_FOUND, "项目不存在");
    }
    return entity;
  }

  /**
   * 将实体转换为响应载体。
   *
   * @param entity 项目实体
   * @return 项目响应载体
   */
  private ProjectDto toDto(ProjectEntity entity) {
    return new ProjectDto(
        String.valueOf(entity.getId()),
        entity.getName(),
        String.valueOf(entity.getTeamId()),
        entity.getRepoUrl(),
        entity.getCreated().toString());
  }

  /**
   * 解析十进制 id 字符串。
   *
   * @param value 原始字符串
   * @return 长整型 id
   */
  private static long parseId(String value) {
    try {
      return Long.parseLong(value.strip());
    } catch (RuntimeException exception) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "团队 id 非法");
    }
  }

  /**
   * 校验文本非空并去空白。
   *
   * @param value 原始文本
   * @param message 非法提示
   * @return 去空白后的文本
   */
  private static String requireText(String value, String message) {
    if (!StringUtils.hasText(value)) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, message);
    }
    String stripped = value.strip();
    if (stripped.length() > 128) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "项目名称不能超过 128 个字符");
    }
    return stripped;
  }

  /**
   * 规范化仓库地址。
   *
   * @param raw 原始仓库地址
   * @return 规范化后的仓库地址或 null
   */
  private static String normalizeRepoUrl(String raw) {
    if (raw == null || raw.isEmpty()) {
      return null;
    }
    String stripped = raw.strip();
    if (stripped.isEmpty()) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "仓库地址非法");
    }
    if (stripped.length() > 512) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "仓库地址不能超过 512 个字符");
    }
    return stripped;
  }

  /**
   * 校验分页参数边界。
   *
   * @param page 页码
   * @param size 每页条数
   */
  private static void validatePage(int page, int size) {
    if (page < 1 || size < 1 || size > 100) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "分页参数非法");
    }
  }

  /**
   * 解析排序参数。
   *
   * @param sort 排序参数
   * @return true 表示降序
   */
  private static boolean resolveDescending(String sort) {
    if (sort == null) {
      return false;
    }
    if ("name".equals(sort)) {
      return false;
    }
    if ("-name".equals(sort)) {
      return true;
    }
    throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "排序参数非法");
  }
}
