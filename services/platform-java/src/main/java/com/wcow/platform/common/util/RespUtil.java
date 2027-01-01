package com.wcow.platform.common.util;

import com.wcow.platform.common.error.ErrorMessageDto;
import java.net.URI;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 控制器响应组装工具。
 *
 * <p>统一把阻塞调用包装到 boundedElastic 线程，并按响应规范组装成功与错误响应：查询返回 200 响应体，创建返回 201 与 Location 响应头，更新与删除返回 204
 * 空响应体，错误返回 {@code application/json} 的 {@link ErrorMessageDto}。
 */
public final class RespUtil {

  /** 工具类禁止实例化。 */
  private RespUtil() {}

  /**
   * 将阻塞调用包装为在 boundedElastic 线程执行的 Mono。
   *
   * @param supplier 返回单个结果的阻塞调用
   * @param <T> 结果类型
   * @return 在 boundedElastic 线程执行并发出结果的 Mono
   */
  public static <T> Mono<T> call(Supplier<T> supplier) {
    return Mono.fromCallable(supplier::get).subscribeOn(Schedulers.boundedElastic());
  }

  /**
   * 将阻塞无返回值调用包装为在 boundedElastic 线程执行的 Mono。
   *
   * @param runnable 阻塞调用
   * @return 在 boundedElastic 线程执行并在完成后发出完成信号的 Mono
   */
  public static Mono<Void> run(Runnable runnable) {
    return Mono.fromRunnable(runnable).subscribeOn(Schedulers.boundedElastic()).then();
  }

  /**
   * 组装 200 成功响应。
   *
   * @param mono 响应体数据流
   * @param <T> 响应体类型
   * @return 携带响应体的 200 响应
   */
  public static <T> Mono<ResponseEntity<T>> ok(Mono<T> mono) {
    return mono.map(ResponseEntity::ok);
  }

  /**
   * 组装 201 创建成功响应，仅携带 Location 响应头且不返回响应体。
   *
   * @param mono 创建结果数据流，用于计算 Location
   * @param location 由创建结果计算资源地址的函数
   * @param <T> 创建结果类型
   * @return 201 与 Location 响应头，无响应体
   */
  public static <T> Mono<ResponseEntity<Void>> created(Mono<T> mono, Function<T, URI> location) {
    return mono.map(value -> ResponseEntity.created(location.apply(value)).build());
  }

  /**
   * 组装 201 创建成功响应，同时携带 Location 响应头与响应体。
   *
   * @param mono 创建结果数据流
   * @param location 由创建结果计算资源地址的函数
   * @param <T> 响应体类型
   * @return 201 与 Location 响应头，携带响应体
   */
  public static <T> Mono<ResponseEntity<T>> createdWithBody(
      Mono<T> mono, Function<T, URI> location) {
    return mono.map(value -> ResponseEntity.created(location.apply(value)).body(value));
  }

  /**
   * 组装 204 无响应体成功响应。
   *
   * @param mono 业务处理完成信号
   * @return 204 空响应
   */
  public static Mono<ResponseEntity<Void>> noContent(Mono<?> mono) {
    return mono.thenReturn(ResponseEntity.noContent().build());
  }

  /**
   * 组装统一错误响应，媒体类型固定为 {@code application/json}。
   *
   * @param status HTTP 状态码
   * @param message 面向调用方的错误消息
   * @return 仅含 message 字段的错误响应
   */
  public static ResponseEntity<ErrorMessageDto> fail(HttpStatusCode status, String message) {
    return ResponseEntity.status(status)
        .contentType(MediaType.APPLICATION_JSON)
        .body(new ErrorMessageDto(message));
  }
}
