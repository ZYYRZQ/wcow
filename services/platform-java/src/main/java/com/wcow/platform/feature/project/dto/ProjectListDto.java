package com.wcow.platform.feature.project.dto;

import java.util.List;

/**
 * 项目分页响应载体。
 *
 * <p>对应 contracts/http/openapi.yaml 的 ProjectList schema，total 与 totalPages 使用十进制字符串。
 *
 * @param total 总记录数
 * @param totalPages 总页数
 * @param list 当前页项目列表
 */
public record ProjectListDto(String total, String totalPages, List<ProjectDto> list) {}
