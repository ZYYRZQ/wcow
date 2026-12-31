package com.wcow.platform.feature.project.dto;

import jakarta.validation.constraints.Size;

/**
 * 更新项目请求载体。
 *
 * <p>支持项目名称与仓库地址局部更新：字段为 null 表示不修改，repoUrl 传空串表示清空仓库地址。
 *
 * @param name 项目名称，可为空，非空时不超过 128 字符
 * @param repoUrl 仓库地址，可为空，非空时不超过 512 字符
 */
public record ProjectUpdateDto(
    @Size(max = 128, message = "项目名称不能超过 128 个字符") String name,
    @Size(max = 512, message = "仓库地址不能超过 512 个字符") String repoUrl) {}
