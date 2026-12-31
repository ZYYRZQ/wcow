package com.wcow.platform.feature.auth.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 刷新会话请求载体。
 *
 * @param refreshToken refresh 令牌，非空
 */
public record SessionRefreshDto(@NotBlank(message = "刷新令牌不能为空") String refreshToken) {}
