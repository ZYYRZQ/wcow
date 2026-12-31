package com.wcow.platform.feature.auth.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 登录请求载体。
 *
 * @param email 登录邮箱，需符合邮箱格式且不超过数据库列长度
 * @param password 登录密码，非空
 */
public record SessionCreateDto(
    @NotBlank(message = "邮箱不能为空") @Email(message = "邮箱格式非法") @Size(max = 254) String email,
    @NotBlank(message = "密码不能为空") String password) {}
