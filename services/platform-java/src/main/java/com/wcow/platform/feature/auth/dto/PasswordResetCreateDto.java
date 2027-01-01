package com.wcow.platform.feature.auth.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 忘记密码请求载体。
 *
 * @param email 邮箱，非空且符合邮箱格式，长度不超过 254
 * @param code 邮箱验证码，6 位数字
 * @param password 新密码，长度 8 到 72 字符，UTF-8 字节上限由服务层校验
 */
public record PasswordResetCreateDto(
    @NotBlank(message = "邮箱不能为空") @Email(message = "邮箱格式非法") @Size(max = 254) String email,
    @NotBlank(message = "验证码不能为空") @Pattern(regexp = "^[0-9]{6}$", message = "验证码格式非法") String code,
    @NotBlank(message = "密码不能为空") @Size(min = 8, max = 72, message = "密码长度为 8 到 72 位")
        String password) {}
