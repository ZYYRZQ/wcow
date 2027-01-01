package com.wcow.platform.feature.user;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.common.util.BcryptUtil;
import com.wcow.platform.feature.user.dto.UserCreateDto;
import com.wcow.platform.feature.user.dto.UserDto;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.dao.DuplicateKeyException;

/**
 * {@link UserService} 的单元测试。
 *
 * <p>覆盖唯一约束冲突映射 409、注册字段规范化与登录密码校验。
 */
class UserServiceTest {

  /** R1：唯一约束冲突返回 409 CONFLICT。 */
  @Test
  void duplicateEmailOrUsernameReturnsConflict() {
    UserMapper mapper = Mockito.mock(UserMapper.class);
    Mockito.when(mapper.insert(Mockito.any(UserEntity.class)))
        .thenThrow(new DuplicateKeyException("duplicate"));
    UserService service = new UserService(mapper);
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class,
            () -> service.create(new UserCreateDto("A@B.com", "password1", "Alice")));
    Assertions.assertEquals(ErrorCode.CONFLICT, exception.getCode());
    Assertions.assertEquals("邮箱或用户名已存在", exception.getMessage());
  }

  /** 注册成功时邮箱与用户名去空白转小写并返回字符串 id。 */
  @Test
  void createNormalizesFieldsAndReturnsStringId() {
    UserMapper mapper = Mockito.mock(UserMapper.class);
    Mockito.when(mapper.insert(Mockito.any(UserEntity.class)))
        .thenAnswer(
            invocation -> {
              UserEntity entity = invocation.getArgument(0);
              entity.setId(12L);
              return 1;
            });
    UserService service = new UserService(mapper);
    UserDto user = service.create(new UserCreateDto(" A@B.COM ", "password1", " Alice "));
    Assertions.assertEquals("12", user.id());
    Assertions.assertEquals("a@b.com", user.email());
    Assertions.assertEquals("alice", user.displayName());
    Assertions.assertNotNull(user.createdAt());
  }

  /** 登录密码错误返回 401，密码正确返回用户 id。 */
  @Test
  void authenticateChecksPassword() {
    UserMapper mapper = Mockito.mock(UserMapper.class);
    UserEntity entity = new UserEntity();
    entity.setId(5L);
    entity.setEmail("a@b.com");
    entity.setUsername("alice");
    entity.setPasswordHash(BcryptUtil.encode("password1"));
    entity.setCreated(OffsetDateTime.now());
    entity.setUpdated(OffsetDateTime.now());
    Mockito.when(mapper.selectOne(Mockito.any())).thenReturn(entity);
    UserService service = new UserService(mapper);
    Assertions.assertEquals(5L, service.authenticate(" A@B.COM ", "password1"));
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class, () -> service.authenticate("a@b.com", "wrongpass"));
    Assertions.assertEquals(ErrorCode.UNAUTHENTICATED, exception.getCode());
  }
}
