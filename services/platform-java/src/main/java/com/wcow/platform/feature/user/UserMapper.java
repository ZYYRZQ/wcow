package com.wcow.platform.feature.user;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * 用户表数据访问接口。
 *
 * <p>继承 MyBatis-Plus BaseMapper 获得单表增删改查与条件查询能力，由启动类配置的 MapperScan 统一扫描注册。
 */
@Mapper
public interface UserMapper extends BaseMapper<UserEntity> {}
