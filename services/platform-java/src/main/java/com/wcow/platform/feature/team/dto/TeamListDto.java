package com.wcow.platform.feature.team.dto;

import java.util.List;

/**
 * 团队分页响应载体。
 *
 * <p>对应 contracts/http/openapi.yaml 的 TeamList schema，total 与 totalPages 使用十进制字符串。
 *
 * @param total 总记录数
 * @param totalPages 总页数
 * @param list 当前页团队列表
 */
public record TeamListDto(String total, String totalPages, List<TeamDto> list) {}
