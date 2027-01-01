package com.wcow.platform.feature.team.dto;

/**
 * 邀请码响应载体。
 *
 * <p>对应 contracts/http/openapi.yaml 的 Invitation schema，expiresAt 为 RFC 3339 字符串。
 *
 * @param code 8 位邀请码
 * @param expiresAt 过期时间
 */
public record InvitationDto(String code, String expiresAt) {}
