package com.wcow.platform.feature.team.dto;

/**
 * 团队成员关系响应载体。
 *
 * <p>对应 contracts/http/openapi.yaml 的 TeamMembership schema。
 *
 * @param teamId 团队 id
 * @param userId 用户 id
 */
public record TeamMembershipDto(String teamId, String userId) {}
