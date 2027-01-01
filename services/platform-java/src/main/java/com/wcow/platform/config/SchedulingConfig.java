package com.wcow.platform.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 定时任务配置。
 *
 * <p>启用 Spring 定时任务调度，供审计事件定时消费者使用。
 */
@Configuration
@EnableScheduling
public class SchedulingConfig {}
