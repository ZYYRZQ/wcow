package com.wcow.platform.feature.team.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * 加入团队请求载体。
 *
 * @param code 8 位大写邀请码，字符集去除 I、O、0、1
 */
public record TeamMembershipCreateDto(
    @NotBlank(message = "邀请码不能为空") @Pattern(regexp = "^[A-HJ-NP-Z2-9]{8}$", message = "邀请码格式非法")
        String code) {}
