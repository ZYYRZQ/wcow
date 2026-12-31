package com.wcow.platform.feature.team;

import com.wcow.platform.common.context.SubjectContext;
import com.wcow.platform.feature.team.dto.TeamDto;
import com.wcow.platform.web.PlatformExceptionHandler;
import com.wcow.platform.web.TraceContextWebFilter;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * {@link TeamController} 的单元测试。
 *
 * <p>覆盖团队详情 GET 的 ETag 响应头与 If-None-Match 条件请求 304 行为。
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
        .webFilter((exchange, chain) -> {
          SubjectContext.setSubject(exchange, 1L);
          return chain.filter(exchange);
        })
        .build();
  }

  /** T10：无条件 GET 团队详情返回 200 与弱 ETag 响应头。 */
  @Test
  void getTeamReturnsWeakEtag() {
    EntityExchangeResult<byte[]> result =
        webClient()
            .get()
            .uri("/api/v1/teams/10")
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
            .uri("/api/v1/teams/10")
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
        .uri("/api/v1/teams/10")
        .header("If-None-Match", etag)
        .exchange()
        .expectStatus()
        .isNotModified()
        .expectBody()
        .isEmpty();
  }
}
