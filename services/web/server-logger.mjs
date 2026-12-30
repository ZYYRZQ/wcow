/**
 * Web 服务日志预加载模块。
 *
 * 通过 `node --import ./server-logger.mjs` 预加载，将 console.debug/info/log/warn/error
 * 统一改写为 stdout 单行 JSON 日志，并兜底捕获未处理异常与 Promise 拒绝。
 * 级别阈值由环境变量 WCOW_LOG_LEVEL 控制（默认 INFO，非法值回退 INFO）。
 */
import { formatLog, resolveLogLevel, shouldLog } from "./server-log-format.mjs";

// 使用 Symbol.for 作为全局标记，避免模块被重复加载时二次包装导致日志重复输出
const WRAPPED = Symbol.for("wcow.serverLogger");
const PROCESS_WRAPPED = Symbol.for("wcow.serverLoggerProcess");

// 模块加载时解析一次级别阈值，低于阈值的日志不输出
const { level: LOG_LEVEL, invalid: LOG_LEVEL_INVALID } = resolveLogLevel(
  process.env.WCOW_LOG_LEVEL,
);

function writeLog(level, args, onWritten) {
  const payload = formatLog(level, args);
  // 低于 WCOW_LOG_LEVEL 阈值的日志直接丢弃
  if (!shouldLog(payload.level, LOG_LEVEL)) {
    if (onWritten) {
      onWritten();
    }
    return;
  }
  const line = `${JSON.stringify(payload)}\n`;
  // 直接写 process.stdout，避免调用 console.log 触发包装后递归，也避免额外换行或格式
  // 末尾补 \n 对应单行 JSON 的换行分隔
  if (onWritten) {
    process.stdout.write(line, onWritten);
    return;
  }
  process.stdout.write(line);
}

if (!console[WRAPPED]) {
  console[WRAPPED] = true;
  // debug/info/log/warn/error 分别映射到 DEBUG/INFO/INFO/WARN/ERROR，log 视为 INFO
  console.debug = (...args) => writeLog("debug", args);
  console.info = (...args) => writeLog("info", args);
  console.log = (...args) => writeLog("log", args);
  console.warn = (...args) => writeLog("warn", args);
  console.error = (...args) => writeLog("error", args);
}

if (!process[PROCESS_WRAPPED]) {
  process[PROCESS_WRAPPED] = true;
  // 未捕获异常与未处理拒绝写一条 ERROR 日志后退出，退出码固定为 1
  process.on("uncaughtException", (error) => {
    writeLog("error", [error], () => process.exit(1));
  });
  process.on("unhandledRejection", (reason) => {
    const error = reason instanceof Error ? reason : new Error(String(reason));
    writeLog("error", [error], () => process.exit(1));
  });
}

// 模块加载时输出当前生效级别，非法配置先输出 WARN 提示已回退 INFO
if (LOG_LEVEL_INVALID) {
  writeLog("warn", [`WCOW_LOG_LEVEL 非法，回退 INFO: ${process.env.WCOW_LOG_LEVEL}`]);
}
writeLog("info", [`日志级别已生效: ${LOG_LEVEL}`]);
