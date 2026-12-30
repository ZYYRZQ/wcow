/**
 * Web 服务 JSON 日志格式化核心。
 *
 * 输入日志级别与参数，输出符合 `contracts/common/log.schema.json` 的单条日志对象。
 * 关键约束：固定 `service=web`、固定 `+08:00` 毫秒时间戳、级别归一为四级、
 * 首个参数为 Error 时附加结构化 `error` 字段。
 */
import { format } from "node:util";

/**
 * console 方法名到日志契约级别的映射。
 * `log` 归为 `INFO`；`warning` 作为 `warn` 的兼容写法归为 `WARN`。
 */
const LEVEL_MAP = {
  debug: "DEBUG",
  info: "INFO",
  log: "INFO",
  warn: "WARN",
  warning: "WARN",
  error: "ERROR",
};

/**
 * 生成固定 `+08:00` 偏移的毫秒级 ISO 时间戳。
 *
 * @param {Date} [date] 时间来源，默认当前时间
 * @returns {string} 格式为 `YYYY-MM-DDTHH:mm:ss.sss+08:00` 的字符串
 */
export function formatTimestamp(date = new Date()) {
  // 用 getTime()+8h 再替换末尾 Z 的方式换算东八区时间，不依赖宿主机时区，保证跨环境输出一致
  const shifted = new Date(date.getTime() + 8 * 60 * 60 * 1000);
  return shifted.toISOString().replace("Z", "+08:00");
}

function normalizeLevel(level) {
  // 契约只允许 DEBUG/INFO/WARN/ERROR 四级，非字符串与未知级别统一回退 INFO，避免输出非法级别
  if (typeof level !== "string") {
    return "INFO";
  }
  return LEVEL_MAP[level.toLowerCase()] || "INFO";
}

/** 日志级别排序表，用于 WCOW_LOG_LEVEL 阈值过滤比较。 */
const LEVEL_ORDER = {
  DEBUG: 10,
  INFO: 20,
  WARN: 30,
  ERROR: 40,
};

/**
 * 解析 WCOW_LOG_LEVEL 环境变量值。
 *
 * 大小写不敏感，仅允许 DEBUG/INFO/WARN/ERROR；未设置或空白默认 INFO，非法值回退 INFO 并标记 invalid。
 *
 * @param {string|undefined} raw 环境变量原始值
 * @returns {{level: string, invalid: boolean}} 生效级别与是否非法回退
 */
export function resolveLogLevel(raw) {
  if (typeof raw !== "string" || raw.trim() === "") {
    return { level: "INFO", invalid: false };
  }
  const normalized = raw.trim().toUpperCase();
  if (Object.prototype.hasOwnProperty.call(LEVEL_ORDER, normalized)) {
    return { level: normalized, invalid: false };
  }
  return { level: "INFO", invalid: true };
}

/**
 * 判断日志级别是否达到阈值。
 *
 * @param {string} level 归一后的契约级别
 * @param {string} threshold 阈值级别
 * @returns {boolean} 达到或高于阈值返回 true
 */
export function shouldLog(level, threshold) {
  const current = LEVEL_ORDER[level] ?? LEVEL_ORDER.INFO;
  const limit = LEVEL_ORDER[threshold] ?? LEVEL_ORDER.INFO;
  return current >= limit;
}

/**
 * 格式化一条日志对象。
 *
 * @param {string} level 日志级别或 console 方法名，大小写不敏感，非法值回退 INFO
 * @param {unknown[]|unknown} args 参数数组或单个值，数组按 `util.format` 占位符规则拼接为 message
 * @param {Date} [now] 日志时间，默认当前时间
 * @returns {object} 含 timestamp、level、service、message，以及可选 error（type、message、stack 可为 null）的对象
 */
export function formatLog(level, args, now = new Date()) {
  const values = Array.isArray(args) ? args : [args];
  const payload = {
    timestamp: formatTimestamp(now),
    level: normalizeLevel(level),
    service: "web",
    message: values.length > 0 ? format(...values) : "",
  };
  // 首个参数为 Error 时额外序列化结构化错误字段，与契约中的 error 对象对齐
  if (values.length > 0 && values[0] instanceof Error) {
    const error = values[0];
    payload.error = {
      type: error.name || "Error",
      message: error.message || error.name || "Error",
      stack: typeof error.stack === "string" ? error.stack : null,
    };
  }
  return payload;
}
