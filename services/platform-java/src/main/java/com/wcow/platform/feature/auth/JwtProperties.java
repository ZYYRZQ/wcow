package com.wcow.platform.feature.auth;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * JWT 配置属性。
 *
 * <p>绑定 application.yml 中 {@code wcow.jwt} 配置块，access 与 refresh 使用两套独立密钥，保证两类令牌互相不可替代； 密钥至少 32
 * 字节的强度校验在 {@link JwtUtil} 构造期执行。
 */
@Component
@ConfigurationProperties(prefix = "wcow.jwt")
public class JwtProperties {

  /** Authorization 请求头中的令牌前缀，解析时大小写不敏感且可省略。 */
  private String prefix = "bearer";

  /** access 令牌配置。 */
  private Access access = new Access();

  /** refresh 令牌配置。 */
  private Refresh refresh = new Refresh();

  /**
   * 获取令牌前缀。
   *
   * @return 令牌前缀
   */
  public String getPrefix() {
    return prefix;
  }

  /**
   * 设置令牌前缀。
   *
   * @param prefix 令牌前缀
   */
  public void setPrefix(String prefix) {
    this.prefix = prefix;
  }

  /**
   * 获取 access 令牌配置。
   *
   * @return access 配置
   */
  public Access getAccess() {
    return access;
  }

  /**
   * 设置 access 令牌配置。
   *
   * @param access access 配置
   */
  public void setAccess(Access access) {
    this.access = access;
  }

  /**
   * 获取 refresh 令牌配置。
   *
   * @return refresh 配置
   */
  public Refresh getRefresh() {
    return refresh;
  }

  /**
   * 设置 refresh 令牌配置。
   *
   * @param refresh refresh 配置
   */
  public void setRefresh(Refresh refresh) {
    this.refresh = refresh;
  }

  /** access 令牌配置项。 */
  public static class Access {

    /** 签名密钥，至少 32 字节。 */
    private String secret;

    /** 有效期，单位秒，默认 3600。 */
    private long ttl = 3600;

    /**
     * 获取签名密钥。
     *
     * @return 签名密钥
     */
    public String getSecret() {
      return secret;
    }

    /**
     * 设置签名密钥。
     *
     * @param secret 签名密钥
     */
    public void setSecret(String secret) {
      this.secret = secret;
    }

    /**
     * 获取有效期。
     *
     * @return 有效期秒数
     */
    public long getTtl() {
      return ttl;
    }

    /**
     * 设置有效期。
     *
     * @param ttl 有效期秒数
     */
    public void setTtl(long ttl) {
      this.ttl = ttl;
    }
  }

  /** refresh 令牌配置项。 */
  public static class Refresh {

    /** 签名密钥，至少 32 字节。 */
    private String secret;

    /** 有效期，单位秒，默认 7 天。 */
    private long ttl = 604800;

    /**
     * 获取签名密钥。
     *
     * @return 签名密钥
     */
    public String getSecret() {
      return secret;
    }

    /**
     * 设置签名密钥。
     *
     * @param secret 签名密钥
     */
    public void setSecret(String secret) {
      this.secret = secret;
    }

    /**
     * 获取有效期。
     *
     * @return 有效期秒数
     */
    public long getTtl() {
      return ttl;
    }

    /**
     * 设置有效期。
     *
     * @param ttl 有效期秒数
     */
    public void setTtl(long ttl) {
      this.ttl = ttl;
    }
  }
}
