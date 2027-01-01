package com.wcow.platform.feature.auth;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link JwtUtil} 的单元测试。
 *
 * <p>覆盖令牌篡改、算法白名单、过期区分、忽略过期解码、跨密钥解码与弱密钥启动校验。
 */
class JwtUtilTest {

  /** 测试用 access 密钥，长度满足 32 字节下限。 */
  private static final String ACCESS_SECRET = "0123456789abcdef0123456789abcdef-access";

  /** 测试用 refresh 密钥，与 access 密钥互相独立。 */
  private static final String REFRESH_SECRET = "abcdef0123456789abcdef0123456789-refresh";

  /** 测试用 ObjectMapper。 */
  private final JsonMapper mapper = JsonMapper.builder().build();

  /**
   * 构造测试用 JWT 工具。
   *
   * @param accessSecret access 密钥
   * @param refreshSecret refresh 密钥
   * @return JWT 工具
   */
  private JwtUtil createUtil(String accessSecret, String refreshSecret) {
    JwtProperties properties = new JwtProperties();
    properties.getAccess().setSecret(accessSecret);
    properties.getAccess().setTtl(3600);
    properties.getRefresh().setSecret(refreshSecret);
    properties.getRefresh().setTtl(604800);
    return new JwtUtil(properties);
  }

  /** U11：编码后的 payload 段中 iat、exp、ver 保持 JSON 数值。 */
  @Test
  void encodedPayloadKeepsNumericClaims() {
    JwtUtil jwtUtil = createUtil(ACCESS_SECRET, REFRESH_SECRET);
    long now = Instant.now().getEpochSecond();
    String token = jwtUtil.encode(new JwtUtil.Payload("7", now, now + 3600, 3), ACCESS_SECRET);
    String payloadSegment = token.split("\\.", -1)[1];
    Map<?, ?> payload = mapper.readValue(Base64.getUrlDecoder().decode(payloadSegment), Map.class);
    Assertions.assertTrue(payload.get("iat") instanceof Number);
    Assertions.assertTrue(payload.get("exp") instanceof Number);
    Assertions.assertTrue(payload.get("ver") instanceof Number);
    Assertions.assertEquals(3, ((Number) payload.get("ver")).intValue());
  }

  /**
   * 断言抛出未登录平台异常。
   *
   * @param executable 被测操作
   */
  private static void assertNotLoggedIn(Executable executable) {
    PlatformException exception = Assertions.assertThrows(PlatformException.class, executable);
    Assertions.assertEquals(ErrorCode.UNAUTHENTICATED, exception.getCode());
    Assertions.assertEquals("未登录", exception.getMessage());
  }

  /** U1：篡改 payload 段后解码返回未登录。 */
  @Test
  void tamperedPayloadIsRejected() {
    JwtUtil jwtUtil = createUtil(ACCESS_SECRET, REFRESH_SECRET);
    long now = Instant.now().getEpochSecond();
    String token = jwtUtil.encode(new JwtUtil.Payload("7", now, now + 3600, 1), ACCESS_SECRET);
    String[] parts = token.split("\\.", -1);
    char last = parts[1].charAt(parts[1].length() - 1);
    parts[1] = parts[1].substring(0, parts[1].length() - 1) + (last == 'A' ? 'B' : 'A');
    String tampered = String.join(".", parts);
    assertNotLoggedIn(() -> jwtUtil.decode(tampered, ACCESS_SECRET));
  }

  /** U2：header 算法改为 none 的令牌返回未登录。 */
  @Test
  void algNoneTokenIsRejected() {
    JwtUtil jwtUtil = createUtil(ACCESS_SECRET, REFRESH_SECRET);
    long now = Instant.now().getEpochSecond();
    String token = jwtUtil.encode(new JwtUtil.Payload("7", now, now + 3600, 1), ACCESS_SECRET);
    String[] parts = token.split("\\.", -1);
    String header =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString("{\"alg\":\"none\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
    String forged = header + "." + parts[1] + "." + parts[2];
    assertNotLoggedIn(() -> jwtUtil.decode(forged, ACCESS_SECRET));
  }

  /** T2/U3：过期 access 令牌解码返回 403 登录过期。 */
  @Test
  void expiredTokenReturnsLoginExpired() {
    JwtUtil jwtUtil = createUtil(ACCESS_SECRET, REFRESH_SECRET);
    long now = Instant.now().getEpochSecond();
    String token = jwtUtil.encode(new JwtUtil.Payload("7", now - 100, now - 10, 1), ACCESS_SECRET);
    PlatformException exception =
        Assertions.assertThrows(
            PlatformException.class, () -> jwtUtil.decode(token, ACCESS_SECRET));
    Assertions.assertEquals(ErrorCode.LOGIN_EXPIRED, exception.getCode());
    Assertions.assertEquals("登录过期", exception.getMessage());
  }

  /** T1：非三段、非法 base64url、非法 JSON 与非法段结构均返回 401 未登录。 */
  @Test
  void malformedTokensAreRejectedAsNotLoggedIn() {
    JwtUtil jwtUtil = createUtil(ACCESS_SECRET, REFRESH_SECRET);
    String invalidJsonPayload =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString("not-json".getBytes(StandardCharsets.UTF_8));
    String validHeader =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
    assertNotLoggedIn(() -> jwtUtil.decode("only.two", ACCESS_SECRET));
    assertNotLoggedIn(() -> jwtUtil.decode("!!!.!!!.!!!", ACCESS_SECRET));
    assertNotLoggedIn(
        () -> jwtUtil.decode(validHeader + "." + invalidJsonPayload + ".AAAA", ACCESS_SECRET));
  }

  /** U4：忽略过期解码可读取过期令牌声明。 */
  @Test
  void decodeIgnoringExpirationAcceptsExpiredToken() {
    JwtUtil jwtUtil = createUtil(ACCESS_SECRET, REFRESH_SECRET);
    long now = Instant.now().getEpochSecond();
    String token = jwtUtil.encode(new JwtUtil.Payload("7", now - 100, now - 10, 5), ACCESS_SECRET);
    JwtUtil.Payload payload = jwtUtil.decodeIgnoringExpiration(token, ACCESS_SECRET);
    Assertions.assertEquals("7", payload.sub());
    Assertions.assertEquals(5, payload.ver());
  }

  /** U5：refresh 密钥签发的令牌用 access 密钥解码返回未登录。 */
  @Test
  void tokenSignedByRefreshSecretCannotUseAccessSecret() {
    JwtUtil jwtUtil = createUtil(ACCESS_SECRET, REFRESH_SECRET);
    long now = Instant.now().getEpochSecond();
    String token = jwtUtil.encode(new JwtUtil.Payload("7", now, now + 3600, 1), REFRESH_SECRET);
    assertNotLoggedIn(() -> jwtUtil.decode(token, ACCESS_SECRET));
  }

  /** U6：31 字节密钥构造时抛出 IllegalStateException。 */
  @Test
  void shortSecretFailsConstruction() {
    Assertions.assertThrows(
        IllegalStateException.class,
        () -> createUtil("0123456789abcdef0123456789abcde", REFRESH_SECRET));
  }
}
