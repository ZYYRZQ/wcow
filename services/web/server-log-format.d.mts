/** 结构化错误字段，与日志契约的 error 对象对齐。 */
export interface FormattedError {
  type: string;
  message: string;
  stack: string | null;
}

/** 单条 JSON 日志对象，字段遵守 contracts/common/log.schema.json。 */
export interface FormattedLog {
  timestamp: string;
  level: "DEBUG" | "INFO" | "WARN" | "ERROR";
  service: "web";
  message: string;
  error?: FormattedError;
}

/** 生成固定 +08:00 偏移的毫秒级时间戳。 */
export function formatTimestamp(date?: Date): string;

/** 按级别与参数格式化日志对象，非法级别回退 INFO。 */
export function formatLog(
  level: string,
  args: unknown[],
  now?: Date,
): FormattedLog;

/** 解析 WCOW_LOG_LEVEL，返回生效级别与是否非法回退 INFO。 */
export function resolveLogLevel(raw: string | undefined): {
  level: "DEBUG" | "INFO" | "WARN" | "ERROR";
  invalid: boolean;
};

/** 判断日志级别是否达到阈值。 */
export function shouldLog(level: string, threshold: string): boolean;
