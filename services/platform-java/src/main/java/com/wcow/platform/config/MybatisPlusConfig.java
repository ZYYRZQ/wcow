package com.wcow.platform.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * MyBatis-Plus 配置。
 *
 * <p>统一扫描 {@code com.wcow.platform.feature} 下的 Mapper 接口，并注册 PostgreSQL 分页插件， 供团队与项目列表接口使用偏移分页。
 */
@Configuration
@MapperScan("com.wcow.platform.feature")
public class MybatisPlusConfig {

  /**
   * 注册 MyBatis-Plus 拦截器链，包含 PostgreSQL 分页插件。
   *
   * @return 拦截器实例
   */
  @Bean
  public MybatisPlusInterceptor mybatisPlusInterceptor() {
    MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
    interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.POSTGRE_SQL));
    return interceptor;
  }
}
