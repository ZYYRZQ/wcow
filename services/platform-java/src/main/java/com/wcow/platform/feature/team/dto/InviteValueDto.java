package com.wcow.platform.feature.team.dto;

/**
 * 邀请码 Redis 值载体。
 *
 * @param teamId 团队 id
 * @param emailHash 被邀请人邮箱 SHA-256 摘要
 */
public record InviteValueDto(long teamId, String emailHash) {}
