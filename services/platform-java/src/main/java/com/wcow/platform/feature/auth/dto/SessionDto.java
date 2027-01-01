package com.wcow.platform.feature.auth.dto;

/**
 * 登录会话响应载体。
 *
 * <p>对应 contracts/http/openapi.yaml 的 Session schema，仅返回调用方必需的令牌字段。
 *
 * @param accessToken access 令牌
 * @param refreshToken refresh 令牌
 */
public record SessionDto(String accessToken, String refreshToken) {}
