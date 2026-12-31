package com.wcow.platform.feature.team.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/**
 * 创建邀请码请求载体。
 *
 * @param expiresInSeconds 邀请码有效期秒数，可为空默认 86400，取值 60 到 86400
 */
public record InvitationCreateDto(
    @Min(value = 60, message = "有效期不能少于 60 秒") @Max(value = 86400, message = "有效期不能超过 86400 秒")
        Integer expiresInSeconds) {}
