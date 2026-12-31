package com.wcow.platform.feature.project.dto;

/**
 * 项目响应载体。
 *
 * <p>对应 contracts/http/openapi.yaml 的 Project schema，id 与 teamId 为十进制字符串，repoUrl 可为 null。
 *
 * @param id 项目 id
 * @param name 项目名称
 * @param teamId 所属团队 id
 * @param repoUrl 仓库地址，可为 null
 * @param createdAt 创建时间，RFC 3339 字符串
 */
public record ProjectDto(String id, String name, String teamId, String repoUrl, String createdAt) {}
