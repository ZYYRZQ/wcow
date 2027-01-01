package com.wcow.platform.feature.project;

import com.wcow.platform.common.dto.PageDto;
import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.feature.project.dto.ProjectCreateDto;
import com.wcow.platform.feature.project.dto.ProjectDto;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.dao.DuplicateKeyException;

/**
 * {@link ProjectService} 的单元测试。
 *
 * <p>覆盖仓库地址唯一冲突 409、空仓库地址多项目可创建、删除项目级联清理、按团队批量清理项目与分页参数校验。
 */
class ProjectServiceTest {

  /** 项目 Mapper mock。 */
  private ProjectMapper projectMapper;

  /** 被测项目服务。 */
  private ProjectService projectService;

  /** 初始化公共测试依赖。 */
  @BeforeEach
  void setUp() {
    projectMapper = Mockito.mock(ProjectMapper.class);
    projectService = new ProjectService(projectMapper);
  }

  /** P2：非空 repoUrl 重复返回 409。 */
  @Test
  void duplicateRepoUrlReturnsConflict() {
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
    Mockito.when(projectMapper.insert(Mockito.any(ProjectEntity.class)))
        .thenAnswer(
            invocation -> {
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
    Assertions.assertDoesNotThrow(() -> projectService.delete(1L, 5L));
    Mockito.verify(projectMapper).deleteSecretsByProjectId(5L);
    Mockito.verify(projectMapper).deleteTasksByProjectId(5L);
    Mockito.verify(projectMapper).deleteById(5L);
  }

  /** 仓库地址全空白返回 400。 */
  @Test
  void blankRepoUrlReturnsInvalidArgument() {
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class,
            () -> projectService.create(1L, new ProjectCreateDto("p", "10", "   ")));
    Assertions.assertEquals(ErrorCode.INVALID_ARGUMENT, exception.getCode());
  }

  /** P2：按团队删除项目时逐个清理两个项目的 secrets、tasks 与项目记录。 */
  @Test
  void deleteByTeamIdCleansAllProjectsInOrder() {
    ProjectEntity first = project(11L, 10L);
    ProjectEntity second = project(12L, 10L);
    Mockito.when(projectMapper.selectList(Mockito.any())).thenReturn(List.of(first, second));
    projectService.deleteByTeamId(10L);
    org.mockito.InOrder order = Mockito.inOrder(projectMapper);
    order.verify(projectMapper).deleteSecretsByProjectId(11L);
    order.verify(projectMapper).deleteTasksByProjectId(11L);
    order.verify(projectMapper).deleteById(11L);
    order.verify(projectMapper).deleteSecretsByProjectId(12L);
    order.verify(projectMapper).deleteTasksByProjectId(12L);
    order.verify(projectMapper).deleteById(12L);
  }

  /** P3：按团队删除项目时团队无项目正常返回且不执行删除。 */
  @Test
  void deleteByTeamIdWithNoProjectsDoesNothing() {
    Mockito.when(projectMapper.selectList(Mockito.any())).thenReturn(List.of());
    Assertions.assertDoesNotThrow(() -> projectService.deleteByTeamId(10L));
    Mockito.verify(projectMapper, Mockito.never()).deleteSecretsByProjectId(Mockito.anyLong());
    Mockito.verify(projectMapper, Mockito.never()).deleteTasksByProjectId(Mockito.anyLong());
    Mockito.verify(projectMapper, Mockito.never()).deleteById(Mockito.anyLong());
  }

  /** L1：项目列表分页参数越界返回 400。 */
  @Test
  void invalidProjectPaginationReturnsInvalidArgument() {
    PlatformException sizeTooLarge =
        Assertions.assertThrows(
            PlatformException.class,
            () -> projectService.pageMyProjects(List.of(10L), 1, 101, null));
    Assertions.assertEquals(ErrorCode.INVALID_ARGUMENT, sizeTooLarge.getCode());
    PlatformException badSort =
        Assertions.assertThrows(
            PlatformException.class,
            () -> projectService.pageMyProjects(List.of(10L), 1, 10, "foo"));
    Assertions.assertEquals(ErrorCode.INVALID_ARGUMENT, badSort.getCode());
  }

  /** 团队 id 集合为空时返回空分页且不执行分页查询。 */
  @Test
  void pageMyProjectsWithEmptyTeamIdsReturnsEmptyPage() {
    PageDto<ProjectDto> result = projectService.pageMyProjects(List.of(), 1, 10, null);
    Assertions.assertEquals("0", result.total());
    Assertions.assertTrue(result.list().isEmpty());
    Mockito.verify(projectMapper, Mockito.never()).selectPage(Mockito.any(), Mockito.any());
  }

  /** 团队 id 集合非空时按团队查询项目分页结果。 */
  @Test
  @SuppressWarnings("unchecked")
  void pageMyProjectsWithTeamIdsReturnsPagedProjects() {
    com.baomidou.mybatisplus.extension.plugins.pagination.Page<ProjectEntity> page =
        new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 10);
    page.setRecords(List.of(project(11L, 10L)));
    page.setTotal(1L);
    Mockito.when(projectMapper.selectPage(Mockito.any(), Mockito.any())).thenReturn(page);
    PageDto<ProjectDto> result = projectService.pageMyProjects(List.of(10L), 1, 10, "-name");
    Assertions.assertEquals("1", result.total());
    Assertions.assertEquals(1, result.list().size());
    Assertions.assertEquals("11", result.list().get(0).id());
    Mockito.verify(projectMapper).selectPage(Mockito.any(), Mockito.any());
  }

  /**
   * 构造测试项目实体。
   *
   * @param id 项目 id
   * @param teamId 团队 id
   * @return 项目实体
   */
  private static ProjectEntity project(long id, long teamId) {
    ProjectEntity entity = new ProjectEntity();
    entity.setId(id);
    entity.setTeamId(teamId);
    entity.setName("p" + id);
    entity.setCreated(OffsetDateTime.now());
    entity.setUpdated(OffsetDateTime.now());
    return entity;
  }
}
