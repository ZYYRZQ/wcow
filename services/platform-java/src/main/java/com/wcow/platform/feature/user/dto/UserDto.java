package com.wcow.platform.feature.user.dto;

/**
 * 用户响应载体。
 *
 * <p>对应 contracts/http/openapi.yaml 的 User schema，字段结构与 api-development-spec 第 8 节 Long 字符串化规则一致。
 *
 * @param id 用户 id，十进制字符串
 * @param email 邮箱
 * @param displayName 显示名称
 * @param createdAt 创建时间，RFC 3339 字符串
 */
public record UserDto(String id, String email, String displayName, String createdAt) {}
