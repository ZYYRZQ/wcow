package com.wcow.platform.feature.auth;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.feature.auth.dto.TokenPairDto;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 单账号单点会话服务。
 *
 * <p>在无状态 JWT 之上通过 Redis 会话版本号实现主动失效：登录、刷新、登出都会推进版本号，
 * 旧令牌即使签名有效且未过期，也会因版本号不匹配而立即失效。单账号全局仅保留一个会话，新登录会挤掉旧令牌。
 *
 * <p>Redis key 约定（已登记 docs/redis-key-spec.md）：
 *
 * <ul>
 *   <li>{@code wcow:session:ver:{userId}}：当前会话版本号，TTL 与 refresh 有效期一致
 *   <li>{@code wcow:session:replay:{userId}:{oldVersion}}：刷新幂等记录，TTL 10 秒，值为刷新后的新版本号
 * </ul>
 *
 * <p>全部公开方法返回 {@link Mono}，阻塞的 Redis 调用统一在 boundedElastic 线程执行，避免阻塞事件循环。
 */
@Service
public class SessionService {

  /** 会话版本 key 前缀。 */
  private static final String SESSION_PREFIX = "wcow:session:ver:";

  /** 刷新幂等 key 前缀。 */
  private static final String REPLAY_PREFIX = "wcow:session:replay:";

  /** 刷新幂等窗口，单位秒。 */
  private static final long REPLAY_TTL_SECONDS = 10;

  /** 全局单调递增版本号生成器，保证跨重启与多节点不撞号且严格递增。 */
  private static final AtomicLong VERSION = new AtomicLong();

  /** JWT 编解码工具。 */
  private final JwtUtil jwtUtil;

  /** JWT 配置属性。 */
  private final JwtProperties jwtProperties;

  /** Redis 字符串操作模板。 */
  private final StringRedisTemplate redisTemplate;

  /**
   * 构造会话服务。
   *
   * @param jwtUtil JWT 编解码工具
   * @param jwtProperties JWT 配置属性
   * @param redisTemplate Redis 字符串操作模板
   */
  public SessionService(
      JwtUtil jwtUtil, JwtProperties jwtProperties, StringRedisTemplate redisTemplate) {
    this.jwtUtil = jwtUtil;
    this.jwtProperties = jwtProperties;
    this.redisTemplate = redisTemplate;
  }

  /**
   * 为指定用户签发一对新令牌并覆盖当前会话版本。
   *
   * @param userId 用户 id
   * @return 新签发的令牌对
   */
  public Mono<TokenPairDto> generate(long userId) {
    return Mono.fromCallable(() -> generateBlocking(userId))
        .subscribeOn(Schedulers.boundedElastic());
  }

  /**
   * 校验 access 令牌并返回用户 id。
   *
   * @param token access 令牌
   * @return 校验通过的用户 id
   */
  public Mono<Long> auth(String token) {
    return Mono.fromCallable(() -> authBlocking(token)).subscribeOn(Schedulers.boundedElastic());
  }

  /**
   * 使用 refresh 令牌刷新会话令牌。
   *
   * @param refreshToken refresh 令牌
   * @return 新签发的令牌对；并发重复刷新时幂等返回当前版本令牌
   */
  public Mono<TokenPairDto> refresh(String refreshToken) {
    return Mono.fromCallable(() -> refreshBlocking(refreshToken))
        .subscribeOn(Schedulers.boundedElastic());
  }

  /**
   * 登出会话并使该用户全部旧令牌立即失效。
   *
   * @param refreshToken 可选的 refresh 令牌，优先用于定位会话
   * @param accessToken 可选的 access 令牌，refresh 解析失败时兜底
   * @return 完成后信号
   */
  public Mono<Void> logout(String refreshToken, String accessToken) {
    return Mono.fromCallable(
            () -> {
              logoutBlocking(refreshToken, accessToken);
              return Boolean.TRUE;
            })
        .subscribeOn(Schedulers.boundedElastic())
        .then();
  }

  /**
   * 同步签发令牌并写入会话版本号。
   *
   * @param userId 用户 id
   * @return 令牌对
   */
  private TokenPairDto generateBlocking(long userId) {
    long version = nextVersion();
    redisTemplate.opsForValue().set(sessionKey(userId), Long.toString(version), refreshTtl());
    return issue(userId, version);
  }

  /**
   * 同步校验 access 令牌与会话版本号。
   *
   * @param token access 令牌
   * @return 用户 id
   */
  private long authBlocking(String token) {
    JwtUtil.Payload payload = jwtUtil.decode(token, jwtProperties.getAccess().getSecret());
    long userId = Long.parseLong(payload.sub());
    String current = redisTemplate.opsForValue().get(sessionKey(userId));
    if (!StringUtils.hasText(current) || Long.parseLong(current) != payload.ver()) {
      throw expired();
    }
    return userId;
  }

  /**
   * 同步刷新令牌。
   *
   * @param refreshToken refresh 令牌
   * @return 令牌对
   */
  private TokenPairDto refreshBlocking(String refreshToken) {
    JwtUtil.Payload payload = jwtUtil.decode(refreshToken, jwtProperties.getRefresh().getSecret());
    long userId = Long.parseLong(payload.sub());
    String currentRaw = redisTemplate.opsForValue().get(sessionKey(userId));
    if (!StringUtils.hasText(currentRaw)) {
      throw expired();
    }
    long current = Long.parseLong(currentRaw);
    if (current == payload.ver()) {
      // 首次刷新：推进会话版本并写入 10 秒 replay 记录，供并发或重试请求幂等复用
      long version = nextVersion();
      redisTemplate.opsForValue().set(sessionKey(userId), Long.toString(version), refreshTtl());
      redisTemplate
          .opsForValue()
          .set(
              replayKey(userId, payload.ver()),
              Long.toString(version),
              Duration.ofSeconds(REPLAY_TTL_SECONDS));
      return issue(userId, version);
    }
    // 版本已变化：只有 replay 命中且记录的新版本仍等于当前会话版本时才幂等补发
    String replayRaw = redisTemplate.opsForValue().get(replayKey(userId, payload.ver()));
    if (!StringUtils.hasText(replayRaw) || Long.parseLong(replayRaw) != current) {
      throw expired();
    }
    return issue(userId, current);
  }

  /**
   * 同步登出会话。
   *
   * @param refreshToken 可选的 refresh 令牌
   * @param accessToken 可选的 access 令牌
   */
  private void logoutBlocking(String refreshToken, String accessToken) {
    JwtUtil.Payload payload = decodeQuietly(refreshToken, jwtProperties.getRefresh().getSecret());
    if (payload == null) {
      payload = decodeQuietly(accessToken, jwtProperties.getAccess().getSecret());
    }
    if (payload == null) {
      throw expired();
    }
    long userId = Long.parseLong(payload.sub());
    // 推进版本号并续 7 天 TTL，旧 access 与 refresh 令牌立即失效
    redisTemplate.opsForValue().set(sessionKey(userId), Long.toString(nextVersion()), refreshTtl());
  }

  /**
   * 用指定版本号签发一对令牌。
   *
   * @param userId 用户 id
   * @param version 会话版本号
   * @return 令牌对
   */
  private TokenPairDto issue(long userId, long version) {
    long now = Instant.now().getEpochSecond();
    long accessExp = now + jwtProperties.getAccess().getTtl();
    long refreshExp = now + jwtProperties.getRefresh().getTtl();
    String subject = Long.toString(userId);
    String accessToken =
        jwtUtil.encode(
            new JwtUtil.Payload(subject, now, accessExp, version),
            jwtProperties.getAccess().getSecret());
    String refreshToken =
        jwtUtil.encode(
            new JwtUtil.Payload(subject, now, refreshExp, version),
            jwtProperties.getRefresh().getSecret());
    return new TokenPairDto(accessToken, refreshToken, Instant.ofEpochSecond(accessExp).toString());
  }

  /**
   * 宽松解码令牌，失败返回 null。
   *
   * @param token 令牌
   * @param secret 签名密钥
   * @return 令牌声明或 null
   */
  private JwtUtil.Payload decodeQuietly(String token, String secret) {
    if (!StringUtils.hasText(token)) {
      return null;
    }
    try {
      return jwtUtil.decode(token, secret);
    } catch (PlatformException exception) {
      return null;
    }
  }

  /**
   * 生成严格单调递增的会话版本号。
   *
   * @return 新版本号
   */
  private static long nextVersion() {
    return VERSION.updateAndGet(prev -> Math.max(System.currentTimeMillis(), prev + 1));
  }

  /**
   * 构造会话版本 key。
   *
   * @param userId 用户 id
   * @return Redis key
   */
  private static String sessionKey(long userId) {
    return SESSION_PREFIX + userId;
  }

  /**
   * 构造刷新幂等 key。
   *
   * @param userId 用户 id
   * @param oldVersion 刷新前的旧版本号
   * @return Redis key
   */
  private static String replayKey(long userId, long oldVersion) {
    return REPLAY_PREFIX + userId + ":" + oldVersion;
  }

  /**
   * 构造会话 TTL，与 refresh 令牌有效期一致。
   *
   * @return TTL
   */
  private Duration refreshTtl() {
    return Duration.ofSeconds(jwtProperties.getRefresh().getTtl());
  }

  /**
   * 构造登录过期异常。
   *
   * @return 401「登录过期」平台异常
   */
  private static PlatformException expired() {
    return new PlatformException(ErrorCode.UNAUTHENTICATED, "登录过期");
  }
}
