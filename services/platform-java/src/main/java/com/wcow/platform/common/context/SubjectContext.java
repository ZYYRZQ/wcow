package com.wcow.platform.common.context;

import org.springframework.web.server.ServerWebExchange;

/**
 * 请求级登录用户上下文工具。
 *
 * <p>鉴权过滤器校验通过后把用户 id 写入交换属性，控制器通过 {@link #getSubject(ServerWebExchange)} 读取； 免登录接口未携带有效令牌时返回
 * null，不依赖 ThreadLocal，适配 WebFlux 事件循环模型。
 */
public final class SubjectContext {

  /** 交换属性中存放当前登录用户 id 的键名。 */
  public static final String ATTRIBUTE_USER_ID = "wcow.subjectUserId";

  /** 私有构造，禁止实例化工具类。 */
  private SubjectContext() {}

  /**
   * 将当前登录用户 id 写入交换属性。
   *
   * @param exchange 当前请求响应交换对象
   * @param userId 用户 id
   */
  public static void setSubject(ServerWebExchange exchange, long userId) {
    exchange.getAttributes().put(ATTRIBUTE_USER_ID, userId);
  }

  /**
   * 读取当前登录用户 id。
   *
   * @param exchange 当前请求响应交换对象
   * @return 用户 id；免登录请求未识别身份时返回 null
   */
  public static Long getSubject(ServerWebExchange exchange) {
    Object value = exchange.getAttributes().get(ATTRIBUTE_USER_ID);
    if (value instanceof Long userId) {
      return userId;
    }
    return null;
  }
}
