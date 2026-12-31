package com.wcow.platform.feature.auth;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import tools.jackson.databind.ObjectMapper;

/**
 * JWT 编解码工具，固定使用 HS256。
 *
 * <p>令牌为三段式 JWS Compact：base64url(header) + "." + base64url(payload) + "." + base64url(签名)。
 * 解码顺序固定为「三段结构 → JSON 反序列化 → 算法白名单 → 常量时间签名比较 → 过期时间」， 任何结构、算法或签名问题都返回 401「未登录」；结构与签名合法但已过期返回
 * 401「登录过期」。
 *
 * <p>会话是否仍然有效（登出 / 重新登录 / 刷新）由 {@link SessionService} 结合 Redis 版本号判定，本类只负责令牌真伪与有效期。
 */
@Component
public class JwtUtil {

  /** header 中的签名算法标识，解码时要求必须与之一致，防止 alg 被篡改为 none 等。 */
  private static final String ALG = "HS256";

  /** JCA 中的 MAC 算法名称。 */
  private static final String MAC_ALG = "HmacSHA256";

  /** header 中的令牌类型标识。 */
  private static final String TYPE = "JWT";

  /** HS256 密钥最小字节数，32 字节即 256 位。 */
  private static final int MIN_SECRET_BYTES = 32;

  /** base64url 编码器，不带填充，保证令牌可直接放入请求头。 */
  private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();

  /** base64url 解码器，与编码器配套。 */
  private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

  /** 全局 Jackson ObjectMapper，与网关共用容器内唯一 Bean。 */
  private final ObjectMapper objectMapper;

  /**
   * 构造 JWT 工具并在启动期校验两套密钥强度。
   *
   * @param properties JWT 配置属性
   * @param objectMapper 全局 ObjectMapper
   * @throws IllegalStateException 任一密钥缺失或不足 32 字节
   */
  public JwtUtil(JwtProperties properties, ObjectMapper objectMapper) {
    this.objectMapper = objectMapper;
    requireSecret(properties.getAccess().getSecret());
    requireSecret(properties.getRefresh().getSecret());
  }

  /**
   * 将令牌声明编码为 JWS Compact 字符串。
   *
   * @param payload 令牌声明，调用方保证 iat、exp、ver 已填充
   * @param secret 与令牌类型对应的密钥
   * @return 三段式令牌字符串
   */
  public String encode(Payload payload, String secret) {
    String header = segment(new Header(ALG, TYPE));
    String body = segment(payload);
    String signingInput = header + "." + body;
    return signingInput + "." + ENCODER.encodeToString(sign(signingInput, secret));
  }

  /**
   * 解码令牌并校验签名与过期时间。
   *
   * @param token 令牌字符串
   * @param secret 与令牌类型对应的密钥
   * @return 校验通过的令牌声明
   * @throws PlatformException 结构、算法、签名非法返回「未登录」，过期返回「登录过期」
   */
  public Payload decode(String token, String secret) {
    return decode(token, secret, true);
  }

  /**
   * 解码令牌并校验签名，但忽略过期时间。
   *
   * <p>用于免登录接口在携带令牌时识别请求身份，以及登出时宽松解析令牌。
   *
   * @param token 令牌字符串
   * @param secret 与令牌类型对应的密钥
   * @return 签名校验通过的令牌声明
   * @throws PlatformException 结构、算法或签名非法返回「未登录」
   */
  public Payload decodeIgnoringExpiration(String token, String secret) {
    return decode(token, secret, false);
  }

  /**
   * 执行令牌解码与全部校验。
   *
   * @param token 令牌字符串
   * @param secret 签名密钥
   * @param checkExpiration 是否校验过期时间
   * @return 令牌声明
   */
  private Payload decode(String token, String secret, boolean checkExpiration) {
    if (!StringUtils.hasText(token)) {
      throw notLoggedIn();
    }
    // 三段式校验：数量不对说明不是本系统签发的 JWS Compact
    String[] parts = token.split("\\.", -1);
    if (parts.length != 3) {
      throw notLoggedIn();
    }
    Header header;
    Payload payload;
    byte[] signature;
    try {
      header = objectMapper.readValue(DECODER.decode(parts[0]), Header.class);
      payload = objectMapper.readValue(DECODER.decode(parts[1]), Payload.class);
      signature = DECODER.decode(parts[2]);
    } catch (RuntimeException exception) {
      // base64url 解码或 JSON 反序列化失败统一按非法令牌处理
      throw notLoggedIn();
    }
    // 算法白名单：必须显式是 HS256，禁止 none 或其他算法绕过验签
    if (header == null || !ALG.equals(header.alg()) || payload == null) {
      throw notLoggedIn();
    }
    // 常量时间比较，避免通过响应耗时逐步猜测签名
    if (!MessageDigest.isEqual(sign(parts[0] + "." + parts[1], secret), signature)) {
      throw notLoggedIn();
    }
    // exp 为秒级时间戳，小于等于当前时间即视为过期
    if (checkExpiration && payload.exp() <= Instant.now().getEpochSecond()) {
      throw new PlatformException(ErrorCode.UNAUTHENTICATED, "登录过期");
    }
    return payload;
  }

  /**
   * 将对象序列化为 JSON 后做 base64url 编码，得到 JWS 的一段。
   *
   * @param value 待编码对象
   * @return base64url 编码后的字符串
   */
  private String segment(Object value) {
    return ENCODER.encodeToString(objectMapper.writeValueAsBytes(value));
  }

  /**
   * 对签名输入计算 HMAC-SHA256。
   *
   * @param input 待签名文本
   * @param secret 签名密钥
   * @return 原始签名字节
   */
  private byte[] sign(String input, String secret) {
    try {
      Mac mac = Mac.getInstance(MAC_ALG);
      mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), MAC_ALG));
      return mac.doFinal(input.getBytes(StandardCharsets.UTF_8));
    } catch (GeneralSecurityException exception) {
      // JCA 算法缺失或密钥不合法属于部署问题，直接快速失败
      throw new IllegalStateException("JWT 签名失败", exception);
    }
  }

  /**
   * 启动期校验密钥强度。
   *
   * @param secret 密钥
   * @throws IllegalStateException 密钥缺失或不足 32 字节
   */
  private static void requireSecret(String secret) {
    if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
      throw new IllegalStateException("jwt secret 至少 32 字节");
    }
  }

  /**
   * 构造未登录异常。
   *
   * @return 401「未登录」平台异常
   */
  private static PlatformException notLoggedIn() {
    return new PlatformException(ErrorCode.UNAUTHENTICATED, "未登录");
  }

  /**
   * 令牌声明。
   *
   * @param sub 主体标识，即用户 id 的十进制字符串
   * @param iat 签发时间，秒级时间戳
   * @param exp 过期时间，秒级时间戳
   * @param ver 会话版本号，必须与 Redis 当前会话版本一致才放行
   */
  public record Payload(String sub, long iat, long exp, long ver) {}

  /**
   * JWS header。
   *
   * @param alg 签名算法，固定 HS256
   * @param typ 令牌类型，固定 JWT
   */
  private record Header(String alg, String typ) {}
}
