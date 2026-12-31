package com.wcow.platform.feature.project;

import com.wcow.platform.common.context.SubjectContext;
import com.wcow.platform.common.dto.PageDto;
import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.feature.project.dto.ProjectCreateDto;
import com.wcow.platform.feature.project.dto.ProjectDto;
import com.wcow.platform.feature.project.dto.ProjectListDto;
import com.wcow.platform.feature.project.dto.ProjectUpdateDto;
import com.wcow.platform.feature.team.api.ITeamService;
import jakarta.validation.Valid;
import java.net.URI;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 项目控制器。
 *
 * <p>全部接口需要登录，用户 id 从鉴权过滤器写入的 {@link SubjectContext} 读取； 阻塞的数据库调用统一通过 boundedElastic 线程包装。
 */
@RestController
@RequestMapping("/api/v1/projects")
public class ProjectController {

  /** 项目业务服务。 */
  private final ProjectService projectService;

  /** 团队服务接口，用于成员身份判定。 */
  private final ITeamService teamService;

  /**
   * 构造项目控制器。
   *
   * @param projectService 项目业务服务
   * @param teamService 团队服务接口
   */
  public ProjectController(ProjectService projectService, ITeamService teamService) {
    this.projectService = projectService;
    this.teamService = teamService;
  }

  /**
   * 分页查询当前用户所属团队的项目。
   *
   * @param page 页码，默认 1
   * @param size 每页条数，默认 10
   * @param sort 排序参数
   * @param exchange 当前请求响应交换对象
   * @return 200 项目分页结果
   */
  @GetMapping
  public Mono<ResponseEntity<ProjectListDto>> list(
      @RequestParam(defaultValue = "1") Integer page,
      @RequestParam(defaultValue = "10") Integer size,
      @RequestParam(required = false) String sort,
      ServerWebExchange exchange) {
    long userId = requireSubject(exchange);
    int pageValue = page == null ? 1 : page;
    int sizeValue = size == null ? 10 : size;
    return Mono.fromCallable(
            () -> projectService.pageMyProjects(userId, pageValue, sizeValue, sort))
        .subscribeOn(Schedulers.boundedElastic())
        .map(pageData -> ResponseEntity.ok(toListDto(pageData)));
  }

  /**
   * 创建项目。
   *
   * @param request 创建项目请求体
   * @param exchange 当前请求响应交换对象
   * @return 201 与新项目
   */
  @PostMapping
  public Mono<ResponseEntity<ProjectDto>> create(
      @Valid @RequestBody ProjectCreateDto request, ServerWebExchange exchange) {
    long userId = requireSubject(exchange);
    return Mono.fromCallable(
            () -> {
              long teamId = parseTeamId(request.teamId());
              requireMember(teamId, userId);
              return projectService.create(userId, request);
            })
        .subscribeOn(Schedulers.boundedElastic())
        .map(project ->
            ResponseEntity.created(URI.create("/api/v1/projects/" + project.id())).body(project));
  }

  /**
   * 查询项目详情。
   *
   * @param projectId 项目 id
   * @param exchange 当前请求响应交换对象
   * @return 200 项目详情
   */
  @GetMapping("/{projectId}")
  public Mono<ResponseEntity<ProjectDto>> get(
      @PathVariable long projectId, ServerWebExchange exchange) {
    long userId = requireSubject(exchange);
    return Mono.fromCallable(
            () -> {
              long teamId = projectService.teamIdOf(projectId);
              requireMember(teamId, userId);
              return projectService.get(userId, projectId);
            })
        .subscribeOn(Schedulers.boundedElastic())
        .map(project -> ResponseEntity.ok().eTag(etag(project)).body(project));
  }

  /**
   * 局部更新项目。
   *
   * @param projectId 项目 id
   * @param request 更新项目请求体
   * @param exchange 当前请求响应交换对象
   * @return 200 更新后的项目
   */
  @PatchMapping(value = "/{projectId}", consumes = "application/merge-patch+json")
  public Mono<ResponseEntity<ProjectDto>> update(
      @PathVariable long projectId,
      @Valid @RequestBody ProjectUpdateDto request,
      ServerWebExchange exchange) {
    long userId = requireSubject(exchange);
    return Mono.fromCallable(
            () -> {
              long teamId = projectService.teamIdOf(projectId);
              requireMember(teamId, userId);
              return projectService.update(userId, projectId, request);
            })
        .subscribeOn(Schedulers.boundedElastic())
        .map(ResponseEntity::ok);
  }

  /**
   * 删除项目。
   *
   * @param projectId 项目 id
   * @param exchange 当前请求响应交换对象
   * @return 204 空响应
   */
  @DeleteMapping("/{projectId}")
  public Mono<ResponseEntity<Void>> delete(
      @PathVariable long projectId, ServerWebExchange exchange) {
    long userId = requireSubject(exchange);
    return Mono.fromRunnable(
            () -> {
              long teamId = projectService.teamIdOf(projectId);
              requireMember(teamId, userId);
              projectService.delete(userId, projectId);
            })
        .subscribeOn(Schedulers.boundedElastic())
        .then(Mono.just(ResponseEntity.noContent().build()));
  }

  /**
   * 计算项目资源的弱 ETag 校验器。
   *
   * @param project 项目响应载体
   * @return 形如 {@code W/"..."} 的弱 ETag 值
   */
  private static String etag(ProjectDto project) {
    String source =
        project.id()
            + ':'
            + project.name()
            + ':'
            + project.teamId()
            + ':'
            + project.repoUrl()
            + ':'
            + project.createdAt();
    return "W/\"" + Integer.toHexString(source.hashCode()) + "\"";
  }

  /**
   * 将通用分页结果转换为契约列表载体。
   *
   * @param pageData 通用分页结果
   * @return 项目列表载体
   */
  private static ProjectListDto toListDto(PageDto<ProjectDto> pageData) {
    return new ProjectListDto(pageData.total(), pageData.totalPages(), pageData.list());
  }

  /**
   * 读取当前登录用户 id。
   *
   * @param exchange 当前请求响应交换对象
   * @return 用户 id
   */
  private static long requireSubject(ServerWebExchange exchange) {
    Long userId = SubjectContext.getSubject(exchange);
    if (userId == null) {
      throw new PlatformException(ErrorCode.UNAUTHENTICATED, "未登录");
    }
    return userId;
  }

  /**
   * 校验当前用户是否为团队成员。
   *
   * @param teamId 团队 id
   * @param userId 当前用户 id
   */
  private void requireMember(long teamId, long userId) {
    if (!teamService.isMember(teamId, userId)) {
      throw new PlatformException(ErrorCode.PERMISSION_DENIED, "无权限访问该团队");
    }
  }

  /**
   * 解析十进制团队 id 字符串。
   *
   * @param value 原始字符串
   * @return 长整型团队 id
   */
  private static long parseTeamId(String value) {
    try {
      return Long.parseLong(value.strip());
    } catch (RuntimeException exception) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "团队 id 非法");
    }
  }
}
