package com.wcow.platform.app.project;

import com.wcow.platform.app.project.dto.ProjectCreateDto;
import com.wcow.platform.app.project.dto.ProjectDto;
import com.wcow.platform.app.team.TeamService;
import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.dao.DuplicateKeyException;

/**
 * {@link ProjectService} 的单元测试。
 *
 * <p>覆盖非成员创建项目 403、仓库地址唯一冲突 409、空仓库地址多项目可创建与删除项目级联清理。
 */
class ProjectServiceTest {

  /** 项目 Mapper mock。 */
  private ProjectMapper projectMapper;

  /** 团队服务 mock。 */
  private TeamService teamService;

  /** 被测项目服务。 */
  private ProjectService projectService;

  /** 初始化公共测试依赖。 */
  @BeforeEach
  void setUp() {
    projectMapper = Mockito.mock(ProjectMapper.class);
    teamService = Mockito.mock(TeamService.class);
    projectService = new ProjectService(projectMapper, teamService);
  }

  /** P1：非团队成员创建项目返回 403。 */
  @Test
  void nonMemberCannotCreateProject() {
    Mockito.when(teamService.isMember(10L, 2L)).thenReturn(false);
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class,
            () -> projectService.create(2L, new ProjectCreateDto("p", "10", null)));
    Assertions.assertEquals(ErrorCode.PERMISSION_DENIED, exception.getCode());
    Mockito.verify(projectMapper, Mockito.never()).insert(Mockito.any(ProjectEntity.class));
  }

  /** P2：非空 repoUrl 重复返回 409。 */
  @Test
  void duplicateRepoUrlReturnsConflict() {
    Mockito.when(teamService.isMember(10L, 1L)).thenReturn(true);
    Mockito.when(projectMapper.insert(Mockito.any(ProjectEntity.class)))
        .thenThrow(new DuplicateKeyException("duplicate"));
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class,
            () ->
                projectService.create(
                    1L, new ProjectCreateDto("p", "10", " https://example.com/repo.git ")));
    Assertions.assertEquals(ErrorCode.CONFLICT, exception.getCode());
  }

  /** P3：两个项目 repoUrl 均为 null 均可创建成功。 */
  @Test
  void multipleProjectsWithNullRepoUrlSucceed() {
    Mockito.when(teamService.isMember(10L, 1L)).thenReturn(true);
    Mockito.when(projectMapper.insert(Mockito.any(ProjectEntity.class)))
        .thenAnswer(invocation -> {
          ProjectEntity entity = invocation.getArgument(0);
          entity.setId(1L);
          return 1;
        });
    ProjectDto first = projectService.create(1L, new ProjectCreateDto("p1", "10", null));
    ProjectDto second = projectService.create(1L, new ProjectCreateDto("p2", "10", ""));
    Assertions.assertNull(first.repoUrl());
    Assertions.assertNull(second.repoUrl());
    Mockito.verify(projectMapper, Mockito.times(2)).insert(Mockito.any(ProjectEntity.class));
  }

  /** P4：删除项目按 secrets、tasks、projects 顺序清理。 */
  @Test
  void deleteProjectCleansSecretsTasksAndProject() {
    ProjectEntity entity = new ProjectEntity();
    entity.setId(5L);
    entity.setTeamId(10L);
    entity.setName("p");
    entity.setCreated(OffsetDateTime.now());
    entity.setUpdated(OffsetDateTime.now());
    Mockito.when(projectMapper.selectById(5L)).thenReturn(entity);
    Mockito.when(teamService.isMember(10L, 1L)).thenReturn(true);
    Assertions.assertDoesNotThrow(() -> projectService.delete(1L, 5L));
    Mockito.verify(projectMapper).deleteSecretsByProjectId(5L);
    Mockito.verify(projectMapper).deleteTasksByProjectId(5L);
    Mockito.verify(projectMapper).deleteById(5L);
  }

  /** 仓库地址全空白返回 400。 */
  @Test
  void blankRepoUrlReturnsInvalidArgument() {
    Mockito.when(teamService.isMember(10L, 1L)).thenReturn(true);
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class,
            () -> projectService.create(1L, new ProjectCreateDto("p", "10", "   ")));
    Assertions.assertEquals(ErrorCode.INVALID_ARGUMENT, exception.getCode());
  }

  /** L1：项目列表分页参数越界返回 400。 */
  @Test
  void invalidProjectPaginationReturnsInvalidArgument() {
    PlatformException sizeTooLarge =
        Assertions.assertThrows(
            PlatformException.class, () -> projectService.pageMyProjects(1L, 1, 101, null));
    Assertions.assertEquals(ErrorCode.INVALID_ARGUMENT, sizeTooLarge.getCode());
    PlatformException badSort =
        Assertions.assertThrows(
            PlatformException.class, () -> projectService.pageMyProjects(1L, 1, 10, "foo"));
    Assertions.assertEquals(ErrorCode.INVALID_ARGUMENT, badSort.getCode());
  }
}
