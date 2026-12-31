package com.wcow.platform.feature.team;

import com.wcow.platform.common.context.SubjectContext;
import com.wcow.platform.common.dto.PageDto;
import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.feature.team.dto.InvitationCreateDto;
import com.wcow.platform.feature.team.dto.InvitationDto;
import com.wcow.platform.feature.team.dto.TeamCreateDto;
import com.wcow.platform.feature.team.dto.TeamDto;
import com.wcow.platform.feature.team.dto.TeamListDto;
import com.wcow.platform.feature.team.dto.TeamMembershipCreateDto;
import com.wcow.platform.feature.team.dto.TeamMembershipDto;
import com.wcow.platform.feature.team.dto.TeamUpdateDto;
import jakarta.validation.Valid;
import java.net.URI;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 团队、成员与邀请码控制器。
 *
 * <p>全部接口需要登录，用户 id 从鉴权过滤器写入的 {@link SubjectContext} 读取； 阻塞的数据库与 Redis 调用统一通过 boundedElastic
 * 线程包装，避免阻塞事件循环。
 */
@RestController
public class TeamController {

  /** 团队服务。 */
  private final TeamService teamService;

  /** 邀请码服务。 */
  private final InviteService inviteService;

  /**
   * 构造团队控制器。
   *
   * @param teamService 团队服务
   * @param inviteService 邀请码服务
   */
  public TeamController(TeamService teamService, InviteService inviteService) {
    this.teamService = teamService;
    this.inviteService = inviteService;
  }

  /**
   * 分页查询当前用户的团队。
   *
   * @param page 页码，默认 1
   * @param size 每页条数，默认 10
   * @param sort 排序参数
   * @param exchange 当前请求响应交换对象
   * @return 200 团队分页结果
   */
  @GetMapping("/api/v1/teams")
  public Mono<ResponseEntity<TeamListDto>> list(
      @RequestParam(defaultValue = "1") Integer page,
      @RequestParam(defaultValue = "10") Integer size,
      @RequestParam(required = false) String sort,
      ServerWebExchange exchange) {
    long userId = requireSubject(exchange);
    int pageValue = page == null ? 1 : page;
    int sizeValue = size == null ? 10 : size;
    return Mono.fromCallable(() -> teamService.pageMyTeams(userId, pageValue, sizeValue, sort))
        .subscribeOn(Schedulers.boundedElastic())
        .map(pageData -> ResponseEntity.ok(toListDto(pageData)));
  }

  /**
   * 创建团队。
   *
   * @param request 创建团队请求体
   * @param exchange 当前请求响应交换对象
   * @return 201 与新团队
   */
  @PostMapping("/api/v1/teams")
  public Mono<ResponseEntity<TeamDto>> create(
      @Valid @RequestBody TeamCreateDto request, ServerWebExchange exchange) {
    long userId = requireSubject(exchange);
    return Mono.fromCallable(() -> teamService.create(userId, request))
        .subscribeOn(Schedulers.boundedElastic())
        .map(team -> ResponseEntity.created(URI.create("/api/v1/teams/" + team.id())).body(team));
  }

  /**
   * 查询团队详情。
   *
   * @param teamId 团队 id
   * @param exchange 当前请求响应交换对象
   * @return 200 团队详情
   */
  @GetMapping("/api/v1/teams/{teamId}")
  public Mono<ResponseEntity<TeamDto>> get(@PathVariable long teamId, ServerWebExchange exchange) {
    long userId = requireSubject(exchange);
    return Mono.fromCallable(() -> teamService.get(userId, teamId))
        .subscribeOn(Schedulers.boundedElastic())
        .map(team -> ResponseEntity.ok().eTag(etag(team)).body(team));
  }

  /**
   * 更新团队名称，仅创建者可调用。
   *
   * @param teamId 团队 id
   * @param request 更新团队请求体
   * @param exchange 当前请求响应交换对象
   * @return 200 更新后的团队
   */
  @PatchMapping(value = "/api/v1/teams/{teamId}", consumes = "application/merge-patch+json")
  public Mono<ResponseEntity<TeamDto>> update(
      @PathVariable long teamId,
      @Valid @RequestBody TeamUpdateDto request,
      ServerWebExchange exchange) {
    long userId = requireSubject(exchange);
    return Mono.fromCallable(() -> teamService.updateName(userId, teamId, request))
        .subscribeOn(Schedulers.boundedElastic())
        .map(ResponseEntity::ok);
  }

  /**
   * 删除团队，仅创建者可调用。
   *
   * @param teamId 团队 id
   * @param exchange 当前请求响应交换对象
   * @return 204 空响应
   */
  @DeleteMapping("/api/v1/teams/{teamId}")
  public Mono<ResponseEntity<Void>> delete(@PathVariable long teamId, ServerWebExchange exchange) {
    long userId = requireSubject(exchange);
    return Mono.fromRunnable(() -> teamService.delete(userId, teamId))
        .subscribeOn(Schedulers.boundedElastic())
        .then(Mono.just(ResponseEntity.noContent().build()));
  }

  /**
   * 生成邀请码，仅创建者可调用。
   *
   * @param teamId 团队 id
   * @param request 创建邀请码请求体
   * @param exchange 当前请求响应交换对象
   * @return 201 与邀请码
   */
  @PostMapping("/api/v1/teams/{teamId}/invitations")
  public Mono<ResponseEntity<InvitationDto>> createInvitation(
      @PathVariable long teamId,
      @Valid @RequestBody InvitationCreateDto request,
      ServerWebExchange exchange) {
    long userId = requireSubject(exchange);
    return Mono.fromCallable(() -> inviteService.create(userId, teamId, request))
        .subscribeOn(Schedulers.boundedElastic())
        .map(invitation ->
            ResponseEntity.created(
                    URI.create("/api/v1/teams/" + teamId + "/invitations/" + invitation.id()))
                .body(invitation));
  }

  /**
   * 使用邀请码加入团队。
   *
   * @param request 加入团队请求体
   * @param exchange 当前请求响应交换对象
   * @return 201 与成员关系
   */
  @PostMapping("/api/v1/team-memberships")
  public Mono<ResponseEntity<TeamMembershipDto>> join(
      @Valid @RequestBody TeamMembershipCreateDto request, ServerWebExchange exchange) {
    long userId = requireSubject(exchange);
    return Mono.fromCallable(() -> inviteService.join(userId, request))
        .subscribeOn(Schedulers.boundedElastic())
        .map(membership ->
            ResponseEntity.created(
                    URI.create(
                        "/api/v1/teams/" + membership.teamId() + "/members/" + membership.userId()))
                .body(membership));
  }

  /**
   * 移除团队成员，仅创建者可调用。
   *
   * @param teamId 团队 id
   * @param userId 被移除成员用户 id
   * @param exchange 当前请求响应交换对象
   * @return 204 空响应
   */
  @DeleteMapping("/api/v1/teams/{teamId}/members/{userId}")
  public Mono<ResponseEntity<Void>> removeMember(
      @PathVariable long teamId, @PathVariable long userId, ServerWebExchange exchange) {
    long operatorId = requireSubject(exchange);
    return Mono.fromRunnable(() -> teamService.removeMember(operatorId, teamId, userId))
        .subscribeOn(Schedulers.boundedElastic())
        .then(Mono.just(ResponseEntity.noContent().build()));
  }

  /**
   * 计算团队资源的弱 ETag 校验器。
   *
   * @param team 团队响应载体
   * @return 形如 {@code W/"..."} 的弱 ETag 值
   */
  private static String etag(TeamDto team) {
    String source = team.id() + ':' + team.name() + ':' + team.createdAt();
    return "W/\"" + Integer.toHexString(source.hashCode()) + "\"";
  }

  /**
   * 将通用分页结果转换为契约列表载体。
   *
   * @param pageData 通用分页结果
   * @return 团队列表载体
   */
  private static TeamListDto toListDto(PageDto<TeamDto> pageData) {
    return new TeamListDto(pageData.total(), pageData.totalPages(), pageData.list());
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
}
