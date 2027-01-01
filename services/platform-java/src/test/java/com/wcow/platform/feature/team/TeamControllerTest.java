package com.wcow.platform.feature.team;

import com.wcow.platform.common.context.SubjectContext;
import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.feature.team.dto.TeamDto;
import com.wcow.platform.feature.team.dto.TeamMembershipDto;
import com.wcow.platform.feature.team.dto.TeamUpdateDto;
import com.wcow.platform.web.PlatformExceptionHandler;
import com.wcow.platform.web.TraceContextWebFilter;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * {@link TeamController} 的单元测试。
 *
 * <p>覆盖团队创建、更新、邀请码、加入成员的成功响应体规则，团队详情 GET 的 ETag 响应头与 If-None-Match 条件请求 304 行为，以及错误响应仅返回 message。
 */
class TeamControllerTest {

  /** 团队服务 mock。 */
  private TeamService teamService;

  /** 邀请码服务 mock。 */
  private InviteService inviteService;

  /** 被测团队控制器。 */
  private TeamController teamController;

  /** 初始化公共测试依赖。 */
  @BeforeEach
  void setUp() {
    teamService = Mockito.mock(TeamService.class);
    inviteService = Mockito.mock(InviteService.class);
    teamController = new TeamController(teamService, inviteService);
    Mockito.when(teamService.get(1L, 10L))
        .thenReturn(new TeamDto("10", "team", "2026-12-31T00:00:00Z"));
  }

  /**
   * 构建挂载追踪过滤器与登录用户上下文的测试客户端。
   *
   * @return WebTestClient 实例
   */
  private WebTestClient webClient() {
    return WebTestClient.bindToController(teamController)
        .controllerAdvice(new PlatformExceptionHandler())
        .webFilter(new TraceContextWebFilter())
        .webFilter(
            (exchange, chain) -> {
              SubjectContext.setSubject(exchange, 1L);
              return chain.filter(exchange);
            })
        .build();
  }

  /**
   * 构建不注入登录用户上下文的测试客户端。
   *
   * @return WebTestClient 实例
   */
  private WebTestClient webClientWithoutSubject() {
    return WebTestClient.bindToController(teamController)
        .controllerAdvice(new PlatformExceptionHandler())
        .webFilter(new TraceContextWebFilter())
        .build();
  }

  /** T10：无条件 GET 团队详情返回 200 与弱 ETag 响应头。 */
  @Test
  void getTeamReturnsWeakEtag() {
    EntityExchangeResult<byte[]> result =
        webClient()
            .get()
            .uri("/teams/10")
            .exchange()
            .expectStatus()
            .isOk()
            .expectBody()
            .jsonPath("$.name")
            .isEqualTo("team")
            .returnResult();
    String etag = result.getResponseHeaders().getFirst("ETag");
    Assertions.assertNotNull(etag);
    Assertions.assertTrue(etag.startsWith("W/\""), etag);
  }

  /** T9：GET 携带匹配的 If-None-Match 返回 304 且无响应体。 */
  @Test
  void getTeamWithMatchingIfNoneMatchReturnsNotModified() {
    WebTestClient client = webClient();
    String etag =
        client
            .get()
            .uri("/teams/10")
            .exchange()
            .expectStatus()
            .isOk()
            .expectBody()
            .returnResult()
            .getResponseHeaders()
            .getFirst("ETag");
    Assertions.assertNotNull(etag);
    client
        .get()
        .uri("/teams/10")
        .header("If-None-Match", etag)
        .exchange()
        .expectStatus()
        .isNotModified()
        .expectBody()
        .isEmpty();
  }

  /** T10：创建团队返回 201、Location 响应头与空响应体。 */
  @Test
  void createTeamReturnsCreatedWithoutBody() {
    Mockito.when(teamService.create(Mockito.eq(1L), Mockito.eq("team")))
        .thenReturn(new TeamDto("10", "team", "2026-12-31T00:00:00Z"));
    webClient()
        .post()
        .uri("/teams")
        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .bodyValue("name=team")
        .exchange()
        .expectStatus()
        .isCreated()
        .expectHeader()
        .valueEquals("Location", "/api/teams/10")
        .expectBody()
        .isEmpty();
  }

  /** T11：PATCH 团队成功返回 204 空响应体。 */
  @Test
  void updateTeamReturnsNoContent() {
    Mockito.when(
            teamService.updateName(
                Mockito.eq(1L), Mockito.eq(10L), Mockito.any(TeamUpdateDto.class)))
        .thenReturn(new TeamDto("10", "new", "2026-12-31T00:00:00Z"));
    webClient()
        .patch()
        .uri("/teams/10")
        .contentType(MediaType.valueOf("application/merge-patch+json"))
        .bodyValue("{\"name\":\"new\"}")
        .exchange()
        .expectStatus()
        .isNoContent()
        .expectBody()
        .isEmpty();
  }

  /** T2：创建邀请返回 201、Location 指向团队且无响应体。 */
  @Test
  void createInvitationReturnsCreatedWithoutBody() {
    webClient()
        .post()
        .uri("/teams/10/invitations")
        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .bodyValue("email=b@b.com")
        .exchange()
        .expectStatus()
        .isCreated()
        .expectHeader()
        .valueEquals("Location", "/api/teams/10")
        .expectBody()
        .isEmpty();
    Mockito.verify(inviteService).create(1L, 10L, "b@b.com");
  }

  /** T13：创建邀请缺少 email 返回 400 INVALID_ARGUMENT。 */
  @Test
  void createInvitationWithoutEmailReturnsBadRequest() {
    webClient()
        .post()
        .uri("/teams/10/invitations")
        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .bodyValue("other=1")
        .exchange()
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("参数非法");
    Mockito.verifyNoInteractions(inviteService);
  }

  /** T14：非创建者邀请返回 404 团队不存在。 */
  @Test
  void nonCreatorInvitationReturnsNotFound() {
    Mockito.doThrow(new PlatformException(ErrorCode.NOT_FOUND, "团队不存在"))
        .when(inviteService)
        .create(1L, 10L, "b@b.com");
    webClient()
        .post()
        .uri("/teams/10/invitations")
        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .bodyValue("email=b@b.com")
        .exchange()
        .expectStatus()
        .isNotFound()
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("团队不存在");
  }

  /** T12：SubjectContext 缺失时团队接口返回 500 服务内部错误。 */
  @Test
  void missingSubjectReturnsInternal() {
    webClientWithoutSubject()
        .get()
        .uri("/teams")
        .exchange()
        .expectStatus()
        .isEqualTo(500)
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("服务内部错误");
  }

  /** T13：加入团队返回 201、Location 响应头与空响应体。 */
  @Test
  void joinTeamReturnsCreatedWithoutBody() {
    Mockito.when(inviteService.join(Mockito.eq(1L), Mockito.eq("ABCDEFGH")))
        .thenReturn(new TeamMembershipDto("10", "1"));
    webClient()
        .post()
        .uri("/team-memberships")
        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .bodyValue("code=ABCDEFGH")
        .exchange()
        .expectStatus()
        .isCreated()
        .expectHeader()
        .valueEquals("Location", "/api/teams/10/members/1")
        .expectBody()
        .isEmpty();
  }

  /** 团队不存在时错误响应仅返回 message 字段。 */
  @Test
  void getMissingTeamReturnsMessageOnly() {
    Mockito.when(teamService.get(1L, 99L))
        .thenThrow(new PlatformException(ErrorCode.NOT_FOUND, "团队不存在"));
    webClient()
        .get()
        .uri("/teams/99")
        .exchange()
        .expectStatus()
        .isNotFound()
        .expectHeader()
        .contentType(MediaType.APPLICATION_JSON)
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("团队不存在");
  }
}
