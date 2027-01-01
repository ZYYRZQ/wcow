package com.wcow.platform.feature.auth;

import java.util.Set;
import org.springframework.http.HttpMethod;
import org.springframework.util.StringUtils;

/**
 * 鉴权白名单与 Authorization 令牌提取工具。
 *
 * <p>白名单按「路径」或「方法 + 路径」精确匹配，避免使用前后缀通配扩大放行范围； MCP 协议接口统一放行，由网关侧协议版本与上游鉴权负责。
 */
public final class AuthPaths {

  /** 无需登录即可访问的路径集合，任意方法放行。 */
  private static final Set<String> PATH_WHITELIST = Set.of("/health", "/actuator/health", "/mcp");

  /** 无需登录即可访问的「方法 + 路径」集合。 */
  private static final Set<String> PUBLIC_ENDPOINTS =
      Set.of(
          "POST /users",
          "POST /sessions",
          "PATCH /sessions/current",
          "POST /email-codes/registrations",
          "POST /email-codes/password-resets",
          "POST /password-resets");

  /** 私有构造，禁止实例化工具类。 */
  private AuthPaths() {}

  /**
   * 判断请求是否命中鉴权白名单。
   *
   * @param method 请求方法
   * @param path 应用内请求路径（不含统一前缀）
   * @return true 表示无需登录即可访问
   */
  public static boolean isWhitelisted(HttpMethod method, String path) {
    if (PATH_WHITELIST.contains(path) || path.startsWith("/mcp/")) {
      return true;
    }
    return method != null && PUBLIC_ENDPOINTS.contains(method.name() + " " + path);
  }

  /**
   * 从 Authorization 请求头提取令牌。
   *
   * <p>兼容 {@code Bearer <token>}（前缀大小写不敏感，前缀值来自配置）与裸 token 两种写法； 首段不是配置的前缀时按整串令牌处理，交由后续校验判断合法性。
   *
   * @param authorization Authorization 请求头原始值
   * @param prefix 配置的令牌前缀
   * @return 提取出的令牌；请求头缺失或空白时返回 null
   */
  public static String extractToken(String authorization, String prefix) {
    if (!StringUtils.hasText(authorization)) {
      return null;
    }
    String value = authorization.strip();
    int space = value.indexOf(' ');
    if (space < 0) {
      return value;
    }
    String head = value.substring(0, space);
    if (head.equalsIgnoreCase(prefix)) {
      return value.substring(space + 1).strip();
    }
    return value;
  }
}
