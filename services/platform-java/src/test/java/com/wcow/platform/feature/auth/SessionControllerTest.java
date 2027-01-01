package com.wcow.platform.feature.auth;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.common.serialization.JsonSerializer;
import com.wcow.platform.common.trace.TraceConstant;
import com.wcow.platform.common.util.RedisUtil;
import com.wcow.platform.feature.audit.AuditLogService;
import com.wcow.platform.feature.audit.api.IAuditLogService;
import com.wcow.platform.feature.auth.dto.TokenPairDto;
import com.wcow.platform.feature.user.api.IUserService;
import com.wcow.platform.web.PlatformExceptionHandler;
import com.wcow.platform.web.TraceContextWebFilter;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

/**
 * {@link SessionController} 的单元测试。
 *
 * <p>覆盖登录成功写审计与响应、密码错误与邮箱不存在返回 400 不写审计、审计缓冲异常不影响登录、审计详情邮箱规范化与 traceId 透传。
 */
class SessionControllerTest {

  /** 测试用 access 密钥。 */
  private static final String ACCESS_SECRET = "0123456789abcdef0123456789abcdef-access";

  /** 测试用 refresh 密钥。 */
  private static final String REFRESH_SECRET = "abcdef0123456789abcdef0123456789-refresh";

  /** 测试追踪 id。 */
  private static final String TRACE_ID = "0123456789abcdef0123456789abcdef";

  /** JWT 配置。 */
  private JwtProperties properties;

  /** 会话服务 mock。 */
  private SessionService sessionService;

  /** 用户服务 mock。 */
  private IUserService userService;

  /** 审计日志服务 mock。 */
  private IAuditLogService auditLogService;

  /** JSON 序列化门面。 */
  private JsonSerializer jsonSerializer;

  /** 被测控制器。 */
  private SessionController controller;

  /** 初始化公共测试依赖。 */
  @BeforeEach
  void setUp() {
    properties = new JwtProperties();
    properties.getAccess().setSecret(ACCESS_SECRET);
    properties.getAccess().setTtl(3600);
    properties.getRefresh().setSecret(REFRESH_SECRET);
    properties.getRefresh().setTtl(604800);
    sessionService = Mockito.mock(SessionService.class);
    userService = Mockito.mock(IUserService.class);
    auditLogService = Mockito.mock(IAuditLogService.class);
    jsonSerializer = JsonSerializer.create(JsonSerializer.defaultMapper());
    controller =
        new SessionController(
            properties, sessionService, userService, auditLogService, jsonSerializer);
  }

  /**
   * 构建挂载追踪过滤器与统一异常处理的测试客户端。
   *
   * @param target 被测控制器
   * @return WebTestClient 实例
   */
  private WebTestClient client(SessionController target) {
    return WebTestClient.bindToController(target)
        .controllerAdvice(new PlatformExceptionHandler())
        .webFilter(new TraceContextWebFilter())
        .build();
  }

  /** T1/T5：登录成功返回 201 令牌，审计写入 auth.login 且 detail 含规范化小写邮箱与请求 traceId。 */
  @Test
  void loginSuccessWritesAuditAndReturnsTokens() {
    Mockito.when(userService.authenticate("A@B.COM", "password1")).thenReturn(5L);
    Mockito.when(sessionService.generate(5L))
        .thenReturn(Mono.just(new TokenPairDto("access-token", "refresh-token")));
    client(controller)
        .post()
        .uri("/sessions")
        .header(TraceConstant.TRACE_ID_HEADER, TRACE_ID)
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"email\":\"A@B.COM\",\"password\":\"password1\"}")
        .exchange()
        .expectStatus()
        .isCreated()
        .expectHeader()
        .valueEquals("Location", "/api/sessions/current")
        .expectBody()
        .jsonPath("$.accessToken")
        .isEqualTo("access-token")
        .jsonPath("$.refreshToken")
        .isEqualTo("refresh-token");
    ArgumentCaptor<String> detailCaptor = ArgumentCaptor.forClass(String.class);
    Mockito.verify(auditLogService)
        .record(
            Mockito.eq(5L),
            Mockito.eq("auth.login"),
            Mockito.eq(0),
            detailCaptor.capture(),
            Mockito.eq(TRACE_ID));
    Assertions.assertTrue(detailCaptor.getValue().contains("a@b.com"));
    Assertions.assertFalse(detailCaptor.getValue().contains("A@B.COM"));
  }

  /** T11/T2：密码错误返回 400 且不写审计。 */
  @Test
  void loginWithWrongPasswordReturnsBadRequestWithoutAudit() {
    Mockito.when(userService.authenticate("a@b.com", "wrongpass"))
        .thenThrow(new PlatformException(ErrorCode.INVALID_ARGUMENT, "邮箱或密码错误"));
    client(controller)
        .post()
        .uri("/sessions")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"email\":\"a@b.com\",\"password\":\"wrongpass\"}")
        .exchange()
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.message")
        .isEqualTo("邮箱或密码错误");
    Mockito.verifyNoInteractions(auditLogService);
  }

  /** T11/T3：邮箱不存在返回 400 且不写审计。 */
  @Test
  void loginWithMissingEmailReturnsBadRequestWithoutAudit() {
    Mockito.when(userService.authenticate("missing@b.com", "password1"))
        .thenThrow(new PlatformException(ErrorCode.INVALID_ARGUMENT, "邮箱或密码错误"));
    client(controller)
        .post()
        .uri("/sessions")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"email\":\"missing@b.com\",\"password\":\"password1\"}")
        .exchange()
        .expectStatus()
        .isBadRequest();
    Mockito.verifyNoInteractions(auditLogService);
  }

  /** T4：审计缓冲写入异常不影响登录令牌签发。 */
  @Test
  void loginSucceedsWhenAuditBufferFails() {
    RedisUtil redisUtil = Mockito.mock(RedisUtil.class);
    Mockito.doThrow(new RuntimeException("redis down"))
        .when(redisUtil)
        .rPush(Mockito.anyString(), Mockito.anyString());
    AuditLogService realAuditLogService = new AuditLogService(redisUtil, jsonSerializer);
    SessionController realController =
        new SessionController(
            properties, sessionService, userService, realAuditLogService, jsonSerializer);
    Mockito.when(userService.authenticate("a@b.com", "password1")).thenReturn(5L);
    Mockito.when(sessionService.generate(5L))
        .thenReturn(Mono.just(new TokenPairDto("access-token", "refresh-token")));
    client(realController)
        .post()
        .uri("/sessions")
        .contentType(MediaType.APPLICATION_JSON)
        .bodyValue("{\"email\":\"a@b.com\",\"password\":\"password1\"}")
        .exchange()
        .expectStatus()
        .isCreated()
        .expectBody()
        .jsonPath("$.accessToken")
        .isEqualTo("access-token");
  }
}
