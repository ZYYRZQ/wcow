package com.wcow.platform.feature.user.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 用户注册请求载体。
 *
 * @param email 邮箱，需符合邮箱格式且不超过数据库列长度 254
 * @param password 密码，长度 8 到 72 字符，UTF-8 字节上限由服务层校验
 * @param displayName 显示名称，非空且不超过 20 字符，写入数据库前统一小写
 * @param code 邮箱验证码，6 位数字
 */
public record UserCreateDto(
    @NotBlank(message = "邮箱不能为空") @Email(message = "邮箱格式非法") @Size(max = 254) String email,
    @NotBlank(message = "密码不能为空") @Size(min = 8, max = 72, message = "密码长度为 8 到 72 位")
        String password,
    @NotBlank(message = "显示名称不能为空") @Size(max = 20, message = "显示名称不能超过 20 个字符") String displayName,
    @NotBlank(message = "验证码不能为空") @Pattern(regexp = "^[0-9]{6}$", message = "验证码格式非法")
        String code) {}
