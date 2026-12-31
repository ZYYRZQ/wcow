package com.wcow.platform.feature.team.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 创建团队请求载体。
 *
 * @param name 团队名称，非空且不超过 32 字符
 */
public record TeamCreateDto(
    @NotBlank(message = "团队名称不能为空") @Size(max = 32, message = "团队名称不能超过 32 个字符") String name) {}
