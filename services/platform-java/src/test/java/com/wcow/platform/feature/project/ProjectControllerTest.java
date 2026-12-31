package com.wcow.platform.feature.project;

import com.wcow.platform.common.context.SubjectContext;
import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.feature.project.dto.ProjectCreateDto;
import com.wcow.platform.feature.project.dto.ProjectUpdateDto;
import com.wcow.platform.feature.team.api.ITeamService;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

/**
 * {@link ProjectController} 的单元测试。
 *
 * <p>覆盖创建、详情、更新、删除四个端点在非团队成员调用时返回 403 且不调用项目服务。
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
   * 构造带有登录用户身份的模拟请求交换对象。
   *
   * @param userId 登录用户 id
   * @return 模拟请求交换对象
   */
  private static MockServerWebExchange exchangeWithUser(long userId) {
    MockServerWebExchange exchange =
        MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/projects").build());
    SubjectContext.setSubject(exchange, userId);
    return exchange;
  }

  /** P1：非成员创建项目返回 403 且不调用项目服务。 */
  @Test
  void nonMemberCannotCreateProject() {
    MockServerWebExchange exchange = exchangeWithUser(2L);
    Mockito.when(teamService.isMember(10L, 2L)).thenReturn(false);
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class,
            () ->
                projectController.create(new ProjectCreateDto("p", "10", null), exchange).block());
    Assertions.assertEquals(ErrorCode.PERMISSION_DENIED, exception.getCode());
    Mockito.verifyNoInteractions(projectService);
  }

  /** P1：非成员查询项目详情返回 403 且不调用项目服务查询。 */
  @Test
  void nonMemberCannotGetProject() {
    MockServerWebExchange exchange = exchangeWithUser(2L);
    Mockito.when(projectService.teamIdOf(5L)).thenReturn(10L);
    Mockito.when(teamService.isMember(10L, 2L)).thenReturn(false);
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class, () -> projectController.get(5L, exchange).block());
    Assertions.assertEquals(ErrorCode.PERMISSION_DENIED, exception.getCode());
    Mockito.verify(projectService, Mockito.never()).get(Mockito.anyLong(), Mockito.anyLong());
  }

  /** P1：非成员更新项目返回 403 且不调用项目服务更新。 */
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
    Assertions.assertEquals(ErrorCode.PERMISSION_DENIED, exception.getCode());
    Mockito.verify(projectService, Mockito.never())
        .update(Mockito.anyLong(), Mockito.anyLong(), Mockito.any());
  }

  /** P1：非成员删除项目返回 403 且不调用项目服务删除。 */
  @Test
  void nonMemberCannotDeleteProject() {
    MockServerWebExchange exchange = exchangeWithUser(2L);
    Mockito.when(projectService.teamIdOf(5L)).thenReturn(10L);
    Mockito.when(teamService.isMember(10L, 2L)).thenReturn(false);
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class, () -> projectController.delete(5L, exchange).block());
    Assertions.assertEquals(ErrorCode.PERMISSION_DENIED, exception.getCode());
    Mockito.verify(projectService, Mockito.never()).delete(Mockito.anyLong(), Mockito.anyLong());
  }
}
