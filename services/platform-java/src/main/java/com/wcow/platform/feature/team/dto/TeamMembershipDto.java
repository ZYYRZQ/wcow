package com.wcow.platform.feature.team.dto;

/**
 * 团队成员关系响应载体。
 *
 * <p>对应 contracts/http/openapi.yaml 的 TeamMembership schema，role 固定为 member。
 *
 * @param id 成员关系标识
 * @param teamId 团队 id
 * @param userId 用户 id
 * @param role 角色，固定 member
 */
public record TeamMembershipDto(String id, String teamId, String userId, String role) {}
