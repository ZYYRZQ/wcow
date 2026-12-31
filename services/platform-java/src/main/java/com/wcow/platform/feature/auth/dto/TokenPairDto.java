package com.wcow.platform.feature.auth.dto;

/**
 * 内部签发结果载体。
 *
 * <p>仅用于 {@link com.wcow.platform.feature.auth.SessionService} 向控制器传递同一会话版本下的 access / refresh 令牌与
 * access 到期时间，不直接作为 HTTP 响应体返回。
 *
 * @param accessToken access 令牌
 * @param refreshToken refresh 令牌
 * @param expiresAt access 令牌过期时间，RFC 3339 字符串
 */
public record TokenPairDto(String accessToken, String refreshToken, String expiresAt) {}
