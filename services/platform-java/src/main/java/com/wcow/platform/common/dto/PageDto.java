package com.wcow.platform.common.dto;

import java.util.List;

/**
 * 通用分页响应载体。
 *
 * <p>对外暴露的 {@code total} 与 {@code totalPages} 统一使用字符串，避免前端解析大整数时丢精度； 字段结构与
 * contracts/http/openapi.yaml 中的 TeamList、ProjectList 保持一致。
 *
 * @param total 总记录数，十进制字符串
 * @param totalPages 总页数，十进制字符串
 * @param list 当前页数据列表
 * @param <T> 列表元素类型
 */
public record PageDto<T>(String total, String totalPages, List<T> list) {}
