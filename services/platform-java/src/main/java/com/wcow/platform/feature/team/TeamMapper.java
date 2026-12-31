package com.wcow.platform.feature.team;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * 团队表数据访问接口。
 *
 * <p>继承 MyBatis-Plus BaseMapper 获得单表增删改查与分页查询能力。
 */
@Mapper
public interface TeamMapper extends BaseMapper<TeamEntity> {}
