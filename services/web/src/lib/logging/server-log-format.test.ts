// 覆盖目标：时间戳格式与 +08:00 偏移、级别归一、util.format 参数处理、Error 对象序列化、
// WCOW_LOG_LEVEL 阈值过滤与预加载日志行为
import { execFileSync, spawnSync } from "node:child_process";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";

import {
  formatLog,
  formatTimestamp,
  resolveLogLevel,
  shouldLog,
} from "../../../server-log-format.mjs";

const TIMESTAMP_PATTERN = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}\+08:00$/;

/** 构造不含 WCOW_LOG_LEVEL 的基础环境变量，避免宿主机配置影响断言。 */
function baseEnv(extra: Record<string, string> = {}): NodeJS.ProcessEnv {
  const env: NodeJS.ProcessEnv = { ...process.env };
  delete env.WCOW_LOG_LEVEL;
  return { ...env, ...extra };
}

describe("server log format", () => {
  it("w01 maps levels and formats error payloads", () => {
    const cases: Array<[string, string]> = [
      ["log", "INFO"],
      ["info", "INFO"],
      ["debug", "DEBUG"],
      ["warn", "WARN"],
      ["warning", "WARN"],
      ["WARN", "WARN"],
      ["error", "ERROR"],
      ["ERROR", "ERROR"],
    ];
    for (const [level, expected] of cases) {
      const payload = formatLog(level, ["hello"]);
      expect(payload.timestamp).toMatch(TIMESTAMP_PATTERN);
      expect(payload.level).toBe(expected);
      expect(payload.service).toBe("web");
      expect(payload.message).toBe("hello");
      expect("env" in payload).toBe(false);
    }
    // 首个参数为 Error 时应附加结构化 error 字段，message 仍保留文本
    const errorPayload = formatLog("error", [new Error("boom")]);
    expect(errorPayload.level).toBe("ERROR");
    expect(errorPayload.error?.type).toBe("Error");
    expect(errorPayload.error?.message).toBe("boom");
    expect(errorPayload.error?.stack).toContain("Error: boom");
    expect(errorPayload.message).toContain("boom");
    // UTC 时间换算为东八区后应跨天并保留毫秒，校验 +08:00 偏移与跨日边界
    expect(
      formatTimestamp(new Date("2026-12-29T21:18:01.123Z")),
    ).toBe("2026-12-30T05:18:01.123+08:00");
  });

  it("w02 preload emits json lines for console calls", () => {
    const webDir = path.resolve(
      path.dirname(fileURLToPath(import.meta.url)),
      "../../..",
    );
    // 以 --import 预加载日志模块，验证模块加载时输出生效级别，console 调用输出合法 JSON
    const output = execFileSync(
      process.execPath,
      [
        "--import",
        "./server-logger.mjs",
        "-e",
        "console.log('web log'); console.error(new Error('bad'))",
      ],
      { cwd: webDir, encoding: "utf8", env: baseEnv() },
    );
    const lines = output.trim().split("\n");
    expect(lines).toHaveLength(3);
    const startup = JSON.parse(lines[0]);
    expect(startup.level).toBe("INFO");
    expect(startup.message).toBe("日志级别已生效: INFO");
    expect(startup.service).toBe("web");
    const first = JSON.parse(lines[1]);
    expect(first.level).toBe("INFO");
    expect(first.message).toContain("web log");
    expect(first.service).toBe("web");
    expect(first.timestamp).toMatch(TIMESTAMP_PATTERN);
    expect("env" in first).toBe(false);
    const second = JSON.parse(lines[2]);
    expect(second.level).toBe("ERROR");
    expect(second.error.message).toBe("bad");
    expect(second.service).toBe("web");
    expect(second.timestamp).toMatch(TIMESTAMP_PATTERN);
  });

  it("w03 resolves and compares log level thresholds", () => {
    // 未设置或空白默认 INFO，大小写不敏感，非法值回退 INFO 并标记 invalid
    expect(resolveLogLevel(undefined)).toEqual({ level: "INFO", invalid: false });
    expect(resolveLogLevel("  ")).toEqual({ level: "INFO", invalid: false });
    expect(resolveLogLevel("debug")).toEqual({ level: "DEBUG", invalid: false });
    expect(resolveLogLevel("Warn")).toEqual({ level: "WARN", invalid: false });
    expect(resolveLogLevel("verbose")).toEqual({ level: "INFO", invalid: true });
    // 低于阈值返回 false，等于或高于阈值返回 true
    expect(shouldLog("DEBUG", "INFO")).toBe(false);
    expect(shouldLog("INFO", "INFO")).toBe(true);
    expect(shouldLog("ERROR", "WARN")).toBe(true);
  });

  it("w04 filters below threshold and warns on invalid level", () => {
    const webDir = path.resolve(
      path.dirname(fileURLToPath(import.meta.url)),
      "../../..",
    );
    // WCOW_LOG_LEVEL=warn 时启动 INFO 与 console.info 被过滤，仅输出 WARN 日志
    const filtered = execFileSync(
      process.execPath,
      [
        "--import",
        "./server-logger.mjs",
        "-e",
        "console.info('hidden'); console.warn('shown')",
      ],
      { cwd: webDir, encoding: "utf8", env: baseEnv({ WCOW_LOG_LEVEL: "warn" }) },
    );
    const filteredLines = filtered.trim().split("\n");
    expect(filteredLines).toHaveLength(1);
    const warnEntry = JSON.parse(filteredLines[0]);
    expect(warnEntry.level).toBe("WARN");
    expect(warnEntry.message).toBe("shown");

    // 非法级别回退 INFO：输出 WARN 提示与生效级别 INFO，DEBUG 日志被过滤
    const fallback = execFileSync(
      process.execPath,
      [
        "--import",
        "./server-logger.mjs",
        "-e",
        "console.debug('debug-hidden')",
      ],
      { cwd: webDir, encoding: "utf8", env: baseEnv({ WCOW_LOG_LEVEL: "verbose" }) },
    );
    const fallbackLines = fallback.trim().split("\n");
    expect(fallbackLines).toHaveLength(2);
    const warnFallback = JSON.parse(fallbackLines[0]);
    expect(warnFallback.level).toBe("WARN");
    expect(warnFallback.message).toContain("回退 INFO");
    const infoFallback = JSON.parse(fallbackLines[1]);
    expect(infoFallback.level).toBe("INFO");
    expect(infoFallback.message).toBe("日志级别已生效: INFO");
  });

  function runPreloaded(script: string) {
    const webDir = path.resolve(
      path.dirname(fileURLToPath(import.meta.url)),
      "../../..",
    );
    return spawnSync(
      process.execPath,
      ["--import", "./server-logger.mjs", "-e", script],
      { cwd: webDir, encoding: "utf8", env: baseEnv() },
    );
  }

  it("web-01 maps uncaught exception to single error json line", () => {
    // 未捕获异常应输出单行 ERROR 日志并以退出码 1 结束，首行为启动生效级别日志
    const result = runPreloaded(
      "setImmediate(() => { throw new Error('fatal') })",
    );
    expect(result.status).toBe(1);
    const lines = result.stdout.trim().split("\n");
    expect(lines).toHaveLength(2);
    expect(JSON.parse(lines[0]).message).toBe("日志级别已生效: INFO");
    const entry = JSON.parse(lines[1]);
    expect(entry.level).toBe("ERROR");
    expect(entry.service).toBe("web");
    expect(entry.error.message).toBe("fatal");
  });

  it("web-02 maps unhandled rejection error to single error json line", () => {
    // 未处理的 Promise 拒绝（Error 对象）应输出单行 ERROR 日志并以退出码 1 结束
    const result = runPreloaded("Promise.reject(new Error('rejected'))");
    expect(result.status).toBe(1);
    const lines = result.stdout.trim().split("\n");
    expect(lines).toHaveLength(2);
    expect(JSON.parse(lines[0]).message).toBe("日志级别已生效: INFO");
    const entry = JSON.parse(lines[1]);
    expect(entry.level).toBe("ERROR");
    expect(entry.service).toBe("web");
    expect(entry.error.message).toBe("rejected");
  });

  it("web-03 wraps non error rejection reason", () => {
    // 拒绝原因不是 Error 时应包装为 Error，保证 error.message 仍包含原始文本
    const result = runPreloaded("Promise.reject('plain')");
    expect(result.status).toBe(1);
    const lines = result.stdout.trim().split("\n");
    expect(lines).toHaveLength(2);
    expect(JSON.parse(lines[0]).message).toBe("日志级别已生效: INFO");
    const entry = JSON.parse(lines[1]);
    expect(entry.level).toBe("ERROR");
    expect(entry.service).toBe("web");
    expect(entry.error.message).toBe("plain");
  });
});
