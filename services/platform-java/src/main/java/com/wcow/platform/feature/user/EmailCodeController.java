package com.wcow.platform.feature.user;

import com.wcow.platform.common.error.ErrorCode;
import com.wcow.platform.common.error.PlatformException;
import com.wcow.platform.common.util.RespUtil;
import com.wcow.platform.feature.email.api.EmailCodeRules;
import com.wcow.platform.feature.email.api.EmailCodeScene;
import com.wcow.platform.feature.email.api.IEmailCodeService;
import com.wcow.platform.feature.user.api.IUserService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * 邮箱验证码控制器。
 *
 * <p>提供免登录发码端点：注册场景要求邮箱未注册，密码重置场景要求邮箱已注册；请求为表单提交，响应 204 且不返回验证码。
 */
@RestController
public class EmailCodeController {

  /** 邮箱验证码服务。 */
  private final IEmailCodeService emailCodeService;

  /** 用户服务接口，用于校验邮箱是否已注册。 */
  private final IUserService userService;

  /**
   * 构造邮箱验证码控制器。
   *
   * @param emailCodeService 邮箱验证码服务
   * @param userService 用户服务接口
   */
  public EmailCodeController(IEmailCodeService emailCodeService, IUserService userService) {
    this.emailCodeService = emailCodeService;
    this.userService = userService;
  }

  /**
   * 发送注册邮箱验证码，邮箱已注册时拒绝。
   *
   * @param exchange 当前请求响应交换对象
   * @return 204 空响应
   */
  @PostMapping(
      value = "/email-codes/registrations",
      consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
  public Mono<ResponseEntity<Void>> createRegistration(ServerWebExchange exchange) {
    return exchange
        .getFormData()
        .flatMap(
            form ->
                RespUtil.noContent(
                    RespUtil.run(
                        () -> {
                          String email = EmailCodeRules.normalizeEmail(formValue(form, "email"));
                          if (userService.findIdByEmail(email) != null) {
                            throw new PlatformException(ErrorCode.CONFLICT, "用户已存在");
                          }
                          emailCodeService.send(email, EmailCodeScene.REGISTER);
                        })));
  }

  /**
   * 发送密码重置邮箱验证码，邮箱未注册时拒绝。
   *
   * @param exchange 当前请求响应交换对象
   * @return 204 空响应
   */
  @PostMapping(
      value = "/email-codes/password-resets",
      consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
  public Mono<ResponseEntity<Void>> createPasswordReset(ServerWebExchange exchange) {
    return exchange
        .getFormData()
        .flatMap(
            form ->
                RespUtil.noContent(
                    RespUtil.run(
                        () -> {
                          String email = EmailCodeRules.normalizeEmail(formValue(form, "email"));
                          if (userService.findIdByEmail(email) == null) {
                            throw new PlatformException(ErrorCode.NOT_FOUND, "用户不存在");
                          }
                          emailCodeService.send(email, EmailCodeScene.PASSWORD_RESET);
                        })));
  }

  /**
   * 读取必填表单字段，缺失或空白时返回 400。
   *
   * @param form 表单数据
   * @param name 字段名
   * @return 字段值
   */
  private static String formValue(MultiValueMap<String, String> form, String name) {
    String value = form.getFirst(name);
    if (!StringUtils.hasText(value)) {
      throw new PlatformException(ErrorCode.INVALID_ARGUMENT, "参数非法");
    }
    return value;
  }
}
