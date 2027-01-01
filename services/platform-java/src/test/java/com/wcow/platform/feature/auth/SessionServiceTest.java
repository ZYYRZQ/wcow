package com.wcow.platform.feature.auth;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.feature.auth.dto.TokenPairDto;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link SessionService} 的单元测试。
 *
 * <p>通过 Mockito 模拟 Redis 读写，覆盖签发、鉴权版本校验、刷新轮换与幂等、登出与单点登录。
 */
class SessionServiceTest {

  /** 测试用 access 密钥。 */
  private static final String ACCESS_SECRET = "0123456789abcdef0123456789abcdef-access";

  /** 测试用 refresh 密钥。 */
  private static final String REFRESH_SECRET = "abcdef0123456789abcdef0123456789-refresh";

  /** 测试用户 id。 */
  private static final long USER_ID = 7L;

  /** JWT 配置。 */
  private JwtProperties properties;

  /** JWT 工具。 */
  private JwtUtil jwtUtil;

  /** Redis 模板 mock。 */
  private StringRedisTemplate redisTemplate;

  /** Redis 字符串操作 mock。 */
  private ValueOperations<String, String> valueOperations;

  /** 被测会话服务。 */
  private SessionService sessionService;

  /** 初始化公共测试依赖。 */
  @BeforeEach
  @SuppressWarnings("unchecked")
  void setUp() {
    properties = new JwtProperties();
    properties.getAccess().setSecret(ACCESS_SECRET);
    properties.getAccess().setTtl(3600);
    properties.getRefresh().setSecret(REFRESH_SECRET);
    properties.getRefresh().setTtl(604800);
    jwtUtil = new JwtUtil(properties, JsonMapper.builder().build());
    redisTemplate = Mockito.mock(StringRedisTemplate.class);
    valueOperations = Mockito.mock(ValueOperations.class);
    Mockito.when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    sessionService = new SessionService(jwtUtil, properties, redisTemplate);
  }

  /**
   * 构造指定版本的成熟令牌。
   *
   * @param secret 签名密钥
   * @param ttlSeconds 有效期秒数
   * @param version 会话版本号
   * @return 令牌字符串
   */
  private String token(String secret, long ttlSeconds, long version) {
    long now = Instant.now().getEpochSecond();
    return jwtUtil.encode(
        new JwtUtil.Payload(Long.toString(USER_ID), now, now + ttlSeconds, version), secret);
  }

  /**
   * 断言抛出指定错误码与消息的平台异常。
   *
   * @param executable 被测操作
   * @param message 期望消息
   */
  private static void assertExpired(Executable executable, String message) {
    PlatformException exception = Assertions.assertThrows(PlatformException.class, executable);
    Assertions.assertEquals(ErrorCode.UNAUTHENTICATED, exception.getCode());
    Assertions.assertEquals(message, exception.getMessage());
  }

  /** S1：签发后会话版本与令牌 ver 一致，TTL 为 7 天。 */
  @Test
  void generateWritesVersionWithSevenDayTtl() {
    TokenPairDto pair = sessionService.generate(USER_ID).block();
    Assertions.assertNotNull(pair);
    Assertions.assertEquals(
        List.of("accessToken", "refreshToken"),
        java.util.Arrays.stream(TokenPairDto.class.getRecordComponents())
            .map(component -> component.getName())
            .toList());
    ArgumentCaptor<String> valueCaptor = ArgumentCaptor.forClass(String.class);
    Mockito.verify(valueOperations)
        .set(
            Mockito.eq("wcow:session:ver:7"),
            valueCaptor.capture(),
            Mockito.eq(Duration.ofSeconds(604800)));
    long version = Long.parseLong(valueCaptor.getValue());
    JwtUtil.Payload access = jwtUtil.decode(pair.accessToken(), ACCESS_SECRET);
    JwtUtil.Payload refresh = jwtUtil.decode(pair.refreshToken(), REFRESH_SECRET);
    Assertions.assertEquals(version, access.ver());
    Assertions.assertEquals(version, refresh.ver());
    Assertions.assertEquals("7", access.sub());
  }

  /** S2：Redis 会话版本与令牌不一致返回登录过期。 */
  @Test
  void authRejectsVersionMismatch() {
    String accessToken = token(ACCESS_SECRET, 3600, 99);
    Mockito.when(valueOperations.get("wcow:session:ver:7")).thenReturn("1");
    assertExpired(() -> sessionService.auth(accessToken).block(), "登录过期");
  }

  /** S3：会话 key 不存在返回登录过期。 */
  @Test
  void authRejectsMissingSession() {
    String accessToken = token(ACCESS_SECRET, 3600, 1);
    Mockito.when(valueOperations.get("wcow:session:ver:7")).thenReturn(null);
    assertExpired(() -> sessionService.auth(accessToken).block(), "登录过期");
  }

  /** S4：首次刷新轮换版本号、写入 10 秒 replay 记录且旧 access 失效。 */
  @Test
  void refreshRotatesVersionAndWritesReplay() {
    String oldAccess = token(ACCESS_SECRET, 3600, 1);
    String oldRefresh = token(REFRESH_SECRET, 604800, 1);
    Mockito.when(valueOperations.get("wcow:session:ver:7")).thenReturn("1");
    TokenPairDto pair = sessionService.refresh(oldRefresh).block();
    Assertions.assertNotNull(pair);
    ArgumentCaptor<String> versionCaptor = ArgumentCaptor.forClass(String.class);
    Mockito.verify(valueOperations)
        .set(
            Mockito.eq("wcow:session:ver:7"),
            versionCaptor.capture(),
            Mockito.eq(Duration.ofSeconds(604800)));
    long newVersion = Long.parseLong(versionCaptor.getValue());
    Assertions.assertNotEquals(1, newVersion);
    Mockito.verify(valueOperations)
        .set(
            Mockito.eq("wcow:session:replay:7:1"),
            Mockito.eq(Long.toString(newVersion)),
            Mockito.eq(Duration.ofSeconds(10)));
    JwtUtil.Payload newAccess = jwtUtil.decode(pair.accessToken(), ACCESS_SECRET);
    Assertions.assertEquals(newVersion, newAccess.ver());
    Mockito.when(valueOperations.get("wcow:session:ver:7")).thenReturn(Long.toString(newVersion));
    assertExpired(() -> sessionService.auth(oldAccess).block(), "登录过期");
  }

  /** S5：replay 命中时返回当前版本令牌，重复调用结果一致。 */
  @Test
  void refreshReplayHitReturnsCurrentVersionTokens() {
    String oldRefresh = token(REFRESH_SECRET, 604800, 1);
    Mockito.when(valueOperations.get("wcow:session:ver:7")).thenReturn("500");
    Mockito.when(valueOperations.get("wcow:session:replay:7:1")).thenReturn("500");
    TokenPairDto first = sessionService.refresh(oldRefresh).block();
    TokenPairDto second = sessionService.refresh(oldRefresh).block();
    Assertions.assertNotNull(first);
    Assertions.assertEquals(first.accessToken(), second.accessToken());
    Assertions.assertEquals(first.refreshToken(), second.refreshToken());
    JwtUtil.Payload payload = jwtUtil.decode(first.accessToken(), ACCESS_SECRET);
    Assertions.assertEquals(500, payload.ver());
  }

  /** S6：replay 未命中且版本不匹配返回登录过期。 */
  @Test
  void refreshWithoutReplayIsRejected() {
    String oldRefresh = token(REFRESH_SECRET, 604800, 1);
    Mockito.when(valueOperations.get("wcow:session:ver:7")).thenReturn("500");
    Mockito.when(valueOperations.get("wcow:session:replay:7:1")).thenReturn(null);
    assertExpired(() -> sessionService.refresh(oldRefresh).block(), "登录过期");
  }

  /** S7：登出后旧 access 与旧 refresh 均返回登录过期。 */
  @Test
  void logoutInvalidatesOldTokens() {
    String accessToken = token(ACCESS_SECRET, 3600, 1);
    String refreshToken = token(REFRESH_SECRET, 604800, 1);
    sessionService.logout(null, accessToken).block();
    ArgumentCaptor<String> versionCaptor = ArgumentCaptor.forClass(String.class);
    Mockito.verify(valueOperations)
        .set(
            Mockito.eq("wcow:session:ver:7"),
            versionCaptor.capture(),
            Mockito.eq(Duration.ofSeconds(604800)));
    String newVersion = versionCaptor.getValue();
    Assertions.assertNotEquals("1", newVersion);
    Mockito.when(valueOperations.get("wcow:session:ver:7")).thenReturn(newVersion);
    assertExpired(() -> sessionService.auth(accessToken).block(), "登录过期");
    Mockito.when(valueOperations.get("wcow:session:replay:7:1")).thenReturn(null);
    assertExpired(() -> sessionService.refresh(refreshToken).block(), "登录过期");
  }

  /** S8：同一用户第二次登录后第一次访问令牌立即失效。 */
  @Test
  void secondLoginInvalidatesFirstTokens() {
    TokenPairDto first = sessionService.generate(USER_ID).block();
    ArgumentCaptor<String> versionCaptor = ArgumentCaptor.forClass(String.class);
    sessionService.generate(USER_ID).block();
    Mockito.verify(valueOperations, Mockito.times(2))
        .set(
            Mockito.eq("wcow:session:ver:7"),
            versionCaptor.capture(),
            Mockito.eq(Duration.ofSeconds(604800)));
    List<String> versions = versionCaptor.getAllValues();
    Assertions.assertNotEquals(versions.get(0), versions.get(1));
    Mockito.when(valueOperations.get("wcow:session:ver:7")).thenReturn(versions.get(1));
    Assertions.assertNotNull(first);
    assertExpired(() -> sessionService.auth(first.accessToken()).block(), "登录过期");
  }
}
