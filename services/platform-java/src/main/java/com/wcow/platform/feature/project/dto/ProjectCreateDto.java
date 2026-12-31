package com.wcow.platform.feature.project.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 创建项目请求载体。
 *
 * @param name 项目名称，非空且不超过 128 字符
 * @param teamId 所属团队 id，十进制字符串，非空
 * @param repoUrl 仓库地址，可为空，非空值不超过 512 字符
 */
public record ProjectCreateDto(
    @NotBlank(message = "项目名称不能为空") @Size(max = 128, message = "项目名称不能超过 128 个字符") String name,
    @NotBlank(message = "团队 id 不能为空") String teamId,
    @Size(max = 512, message = "仓库地址不能超过 512 个字符") String repoUrl) {}
