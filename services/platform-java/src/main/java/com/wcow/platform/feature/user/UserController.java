package com.wcow.platform.feature.user;

import com.wcow.platform.feature.user.dto.UserCreateDto;
import com.wcow.platform.feature.user.dto.UserDto;
import jakarta.validation.Valid;
import java.net.URI;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 用户控制器。
 *
 * <p>提供免登录注册端点，阻塞的 BCrypt 计算与数据库写入统一在 boundedElastic 线程执行。
 */
@RestController
@RequestMapping("/api/v1/users")
public class UserController {

  /** 用户业务服务。 */
  private final UserService userService;

  /**
   * 构造用户控制器。
   *
   * @param userService 用户业务服务
   */
  public UserController(UserService userService) {
    this.userService = userService;
  }

  /**
   * 注册用户。
   *
   * @param request 注册请求体
   * @return 201 与 Location 响应头及新用户载体
   */
  @PostMapping
  public Mono<ResponseEntity<UserDto>> create(@Valid @RequestBody UserCreateDto request) {
    return Mono.fromCallable(() -> userService.create(request))
        .subscribeOn(Schedulers.boundedElastic())
        .map(user -> ResponseEntity.created(URI.create("/api/v1/users/" + user.id())).body(user));
  }
}
