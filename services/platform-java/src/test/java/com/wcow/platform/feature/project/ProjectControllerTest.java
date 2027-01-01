package com.wcow.platform.feature.project;

import com.wcow.platform.common.context.SubjectContext;
import com.wcow.platform.common.dto.PageDto;
import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.feature.project.dto.ProjectCreateDto;
import com.wcow.platform.feature.project.dto.ProjectDto;
import com.wcow.platform.feature.project.dto.ProjectUpdateDto;
import com.wcow.platform.feature.team.api.ITeamService;
import com.wcow.platform.web.PlatformExceptionHandler;
import com.wcow.platform.web.TraceContextWebFilter;
import java.util.List;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * {@link ProjectController} 的单元测试。
 *
 * <p>覆盖创建、详情、更新、删除四个端点在非团队成员调用时返回 404 团队不存在且不调用项目服务，以及创建 201 空响应体、PATCH 204 空响应体、上下文缺失 500 与错误响应仅返回
 * message。
 */
class ProjectControllerTest {

  /** 项目服务 mock。 */
  private ProjectService projectService;

  /** 团队服务 mock。 */
  private ITeamService teamService;

  /** 被测项目控制器。 */
  private ProjectController projectController;

  /** 初始化公共测试依赖。 */
  @BeforeEach
  void setUp() {
    projectService = Mockito.mock(ProjectService.class);
    teamService = Mockito.mock(ITeamService.class);
    projectController = new ProjectController(projectService, teamService);
  }

  /**
   * 构建挂载异常处理、追踪过滤器与登录用户上下文的测试客户端。
   *
   * @return WebTestClient 实例
   */
  private WebTestClient webClient() {
    Mockito.when(projectService.teamIdOf(5L)).thenReturn(10L);
    Mockito.when(teamService.isMember(10L, 1L)).thenReturn(true);
    Mockito.when(
            projectService.update(
                Mockito.eq(1L), Mockito.eq(5L), Mockito.any(ProjectUpdateDto.class)))
        .thenReturn(new ProjectDto("5", "new", "10", null, "2026-12-31T00:00:00Z"));
    return WebTestClient.bindToController(projectController)
        .controllerAdvice(new PlatformExceptionHandler())
        .webFilter(new TraceContextWebFilter())
        .webFilter(
            (exchange, chain) -> {
              SubjectContext.setSubject(exchange, 1L);
              return chain.filter(exchange);
            })
        .build();
  }

  /** L3：GET /projects 响应仅含 total、list，不包含 totalPages。 */
  @Test
  void listProjectsReturnsMinimalPageFields() {
    Mockito.when(teamService.listTeamIdsByUser(1L)).thenReturn(List.of(10L));
    Mockito.when(projectService.pageMyProjects(List.of(10L), 1, 10, null))
        .thenReturn(new PageDto<>("0", List.of()));
    webClient()
        .get()
        .uri("/projects")
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.total")
        .isEqualTo("0")
        .jsonPath("$.list")
        .isEmpty()
        .jsonPath("$.totalPages")
        .doesNotExist();
  }

  /** T16：PATCH 请求体为 application/json 返回 415 与不支持的媒体类型消息。 */
  @Test
  void patchWithJsonContentTypeReturnsUnsupportedMediaType() {
    webClient()
        .patch()
        .uri("/projects/5")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"name\":\"new\"}")
        .exchange()
        .expectStatus()
        .isEqualTo(415)
        .expectHeader()
        .contentType(MediaType.APPLICATION_JSON)
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("不支持的媒体类型");
    Mockito.verify(projectService, Mockito.never())
        .update(Mockito.anyLong(), Mockito.anyLong(), Mockito.any());
  }

  /** T14：PATCH 请求体为 application/merge-patch+json 返回 204 空响应体。 */
  @Test
  void patchWithMergePatchContentTypeUpdatesProject() {
    webClient()
        .patch()
        .uri("/projects/5")
        .contentType(MediaType.valueOf("application/merge-patch+json"))
        .bodyValue("{\"name\":\"new\"}")
        .exchange()
        .expectStatus()
        .isNoContent()
        .expectBody()
        .isEmpty();
    Mockito.verify(projectService)
        .update(Mockito.eq(1L), Mockito.eq(5L), Mockito.any(ProjectUpdateDto.class));
  }

  /** T15：创建项目返回 201、Location 响应头与空响应体。 */
  @Test
  void createProjectReturnsCreatedWithoutBody() {
    Mockito.when(teamService.isMember(10L, 1L)).thenReturn(true);
    Mockito.when(projectService.create(Mockito.eq(1L), Mockito.any(ProjectCreateDto.class)))
        .thenReturn(new ProjectDto("5", "p", "10", null, "2026-12-31T00:00:00Z"));
    webClient()
        .post()
        .uri("/projects")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"name\":\"p\",\"teamId\":\"10\"}")
        .exchange()
        .expectStatus()
        .isCreated()
        .expectHeader()
        .valueEquals("Location", "/api/projects/5")
        .expectBody()
        .isEmpty();
  }

  /**
   * 构造带有登录用户身份的模拟请求交换对象。
   *
   * @param userId 登录用户 id
   * @return 模拟请求交换对象
   */
  private static MockServerWebExchange exchangeWithUser(long userId) {
    MockServerWebExchange exchange =
        MockServerWebExchange.from(MockServerHttpRequest.get("/projects").build());
    SubjectContext.setSubject(exchange, userId);
    return exchange;
  }

  /** P1/T15：非成员创建项目返回 404 团队不存在且不调用项目服务。 */
  @Test
  void nonMemberCannotCreateProject() {
    MockServerWebExchange exchange = exchangeWithUser(2L);
    Mockito.when(teamService.isMember(10L, 2L)).thenReturn(false);
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class,
            () ->
                projectController.create(new ProjectCreateDto("p", "10", null), exchange).block());
    Assertions.assertEquals(ErrorCode.NOT_FOUND, exception.getCode());
    Assertions.assertEquals("团队不存在", exception.getMessage());
    Mockito.verifyNoInteractions(projectService);
  }

  /** P1/T15：非成员查询项目详情返回 404 团队不存在且不调用项目服务查询。 */
  @Test
  void nonMemberCannotGetProject() {
    MockServerWebExchange exchange = exchangeWithUser(2L);
    Mockito.when(projectService.teamIdOf(5L)).thenReturn(10L);
    Mockito.when(teamService.isMember(10L, 2L)).thenReturn(false);
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class, () -> projectController.get(5L, exchange).block());
    Assertions.assertEquals(ErrorCode.NOT_FOUND, exception.getCode());
    Assertions.assertEquals("团队不存在", exception.getMessage());
    Mockito.verify(projectService, Mockito.never()).get(Mockito.anyLong(), Mockito.anyLong());
  }

  /** P1/T15：非成员更新项目返回 404 团队不存在且不调用项目服务更新。 */
  @Test
  void nonMemberCannotUpdateProject() {
    MockServerWebExchange exchange = exchangeWithUser(2L);
    Mockito.when(projectService.teamIdOf(5L)).thenReturn(10L);
    Mockito.when(teamService.isMember(10L, 2L)).thenReturn(false);
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class,
            () ->
                projectController.update(5L, new ProjectUpdateDto("new", null), exchange).block());
    Assertions.assertEquals(ErrorCode.NOT_FOUND, exception.getCode());
    Assertions.assertEquals("团队不存在", exception.getMessage());
    Mockito.verify(projectService, Mockito.never())
        .update(Mockito.anyLong(), Mockito.anyLong(), Mockito.any());
  }

  /** P1/T15：非成员删除项目返回 404 团队不存在且不调用项目服务删除。 */
  @Test
  void nonMemberCannotDeleteProject() {
    MockServerWebExchange exchange = exchangeWithUser(2L);
    Mockito.when(projectService.teamIdOf(5L)).thenReturn(10L);
    Mockito.when(teamService.isMember(10L, 2L)).thenReturn(false);
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class, () -> projectController.delete(5L, exchange).block());
    Assertions.assertEquals(ErrorCode.NOT_FOUND, exception.getCode());
    Assertions.assertEquals("团队不存在", exception.getMessage());
    Mockito.verify(projectService, Mockito.never()).delete(Mockito.anyLong(), Mockito.anyLong());
  }

  /** T12：SubjectContext 缺失时项目接口返回 500 服务内部错误。 */
  @Test
  void missingSubjectReturnsInternal() {
    WebTestClient client =
        WebTestClient.bindToController(projectController)
            .controllerAdvice(new PlatformExceptionHandler())
            .webFilter(new TraceContextWebFilter())
            .build();
    client
        .get()
        .uri("/projects")
        .exchange()
        .expectStatus()
        .isEqualTo(500)
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("服务内部错误");
  }

  /** T15：非成员 HTTP 调用创建项目返回 404 团队不存在。 */
  @Test
  void nonMemberCreateProjectReturnsNotFoundResponse() {
    Mockito.when(teamService.isMember(10L, 1L)).thenReturn(false);
    WebTestClient client =
        WebTestClient.bindToController(projectController)
            .controllerAdvice(new PlatformExceptionHandler())
            .webFilter(new TraceContextWebFilter())
            .webFilter(
                (exchange, chain) -> {
                  SubjectContext.setSubject(exchange, 1L);
                  return chain.filter(exchange);
                })
            .build();
    client
        .post()
        .uri("/projects")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"name\":\"p\",\"teamId\":\"10\"}")
        .exchange()
        .expectStatus()
        .isNotFound()
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("团队不存在");
  }
}
