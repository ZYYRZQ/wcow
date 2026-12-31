package com.wcow.platform.feature.auth.dto;

/**
 * 登录会话响应载体。
 *
 * <p>对应 contracts/http/openapi.yaml 的 Session schema，字段均为字符串，时间为 RFC 3339 格式。
 *
 * @param id 会话标识，去除连字符的 32 位 UUID
 * @param accessToken access 令牌
 * @param refreshToken refresh 令牌
 * @param expiresAt access 令牌过期时间
 */
public record SessionDto(String id, String accessToken, String refreshToken, String expiresAt) {}
