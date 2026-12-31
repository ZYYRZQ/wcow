package com.wcow.platform.feature.team.dto;

/**
 * 团队响应载体。
 *
 * <p>对应 contracts/http/openapi.yaml 的 Team schema，id 为十进制字符串，时间为 RFC 3339 字符串。
 *
 * @param id 团队 id
 * @param name 团队名称
 * @param createdAt 创建时间
 */
public record TeamDto(String id, String name, String createdAt) {}
