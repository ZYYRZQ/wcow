package com.wcow.platform.common.logging;

import java.util.Locale;

/**
 * 日志级别配置解析工具。
 *
 * <p>读取环境变量 WCOW_LOG_LEVEL（大小写不敏感，允许 DEBUG/INFO/WARN/ERROR），未设置或空白默认 INFO，非法值回退 INFO；解析结果写入系统属性
 * wcow.log.level，供 log4j2-spring.yaml 的 Root level 引用。
 */
public final class LogLevelResolver {

  /** 控制日志级别阈值的环境变量名。 */
  public static final String ENV_KEY = "WCOW_LOG_LEVEL";

  /** 保存解析后日志级别的系统属性名。 */
  public static final String SYSTEM_PROPERTY = "wcow.log.level";

  /** 默认日志级别。 */
  public static final String DEFAULT_LEVEL = "INFO";

  /** 私有构造，禁止实例化工具类。 */
  private LogLevelResolver() {}

  /**
   * 解析原始级别字符串为契约允许的级别名。
   *
   * @param raw 环境变量原始值，可为 null
   * @return DEBUG、INFO、WARN 或 ERROR；未设置、空白或非法值返回 INFO
   */
  public static String resolve(String raw) {
    if (raw == null || raw.strip().isEmpty()) {
      return DEFAULT_LEVEL;
    }
    String normalized = raw.strip().toUpperCase(Locale.ROOT);
    return switch (normalized) {
      case "DEBUG", "INFO", "WARN", "ERROR" -> normalized;
      default -> DEFAULT_LEVEL;
    };
  }

  /**
   * 读取环境变量解析级别并写入系统属性。
   *
   * @return 解析后的生效级别名
   */
  public static String apply() {
    String effective = resolve(System.getenv(ENV_KEY));
    System.setProperty(SYSTEM_PROPERTY, effective);
    return effective;
  }
}
