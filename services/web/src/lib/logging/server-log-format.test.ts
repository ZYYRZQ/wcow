import { execFileSync, spawnSync } from "node:child_process";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";

import { formatLog, formatTimestamp } from "../../../server-log-format.mjs";

const TIMESTAMP_PATTERN = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}\+08:00$/;

describe("server log format", () => {
  it("w01 maps levels and formats error payloads", () => {
    const cases: Array<[string, string]> = [
      ["log", "INFO"],
      ["info", "INFO"],
      ["debug", "DEBUG"],
      ["warn", "WARN"],
      ["error", "ERROR"],
    ];
    for (const [level, expected] of cases) {
      const payload = formatLog(level, ["hello"]);
      expect(payload.timestamp).toMatch(TIMESTAMP_PATTERN);
      expect(payload.level).toBe(expected);
      expect(payload.service).toBe("web");
      expect(payload.message).toBe("hello");
      expect("env" in payload).toBe(false);
    }
    const errorPayload = formatLog("error", [new Error("boom")]);
    expect(errorPayload.level).toBe("ERROR");
    expect(errorPayload.error?.type).toBe("Error");
    expect(errorPayload.error?.message).toBe("boom");
    expect(errorPayload.error?.stack).toContain("Error: boom");
    expect(errorPayload.message).toContain("boom");
    expect(
      formatTimestamp(new Date("2026-12-29T21:18:01.123Z")),
    ).toBe("2026-12-30T05:18:01.123+08:00");
  });

  it("w02 preload emits json lines for console calls", () => {
    const webDir = path.resolve(
      path.dirname(fileURLToPath(import.meta.url)),
      "../../..",
    );
    const output = execFileSync(
      process.execPath,
      [
        "--import",
        "./server-logger.mjs",
        "-e",
        "console.log('web log'); console.error(new Error('bad'))",
      ],
      { cwd: webDir, encoding: "utf8" },
    );
    const lines = output.trim().split("\n");
    expect(lines).toHaveLength(2);
    const first = JSON.parse(lines[0]);
    expect(first.level).toBe("INFO");
    expect(first.message).toContain("web log");
    expect(first.service).toBe("web");
    expect(first.timestamp).toMatch(TIMESTAMP_PATTERN);
    expect("env" in first).toBe(false);
    const second = JSON.parse(lines[1]);
    expect(second.level).toBe("ERROR");
    expect(second.error.message).toBe("bad");
    expect(second.service).toBe("web");
    expect(second.timestamp).toMatch(TIMESTAMP_PATTERN);
  });

  function runPreloaded(script: string) {
    const webDir = path.resolve(
      path.dirname(fileURLToPath(import.meta.url)),
      "../../..",
    );
    return spawnSync(
      process.execPath,
      ["--import", "./server-logger.mjs", "-e", script],
      { cwd: webDir, encoding: "utf8" },
    );
  }

  it("web-01 maps uncaught exception to single error json line", () => {
    const result = runPreloaded(
      "setImmediate(() => { throw new Error('fatal') })",
    );
    expect(result.status).toBe(1);
    const lines = result.stdout.trim().split("\n");
    expect(lines).toHaveLength(1);
    const entry = JSON.parse(lines[0]);
    expect(entry.level).toBe("ERROR");
    expect(entry.service).toBe("web");
    expect(entry.error.message).toBe("fatal");
  });

  it("web-02 maps unhandled rejection error to single error json line", () => {
    const result = runPreloaded("Promise.reject(new Error('rejected'))");
    expect(result.status).toBe(1);
    const lines = result.stdout.trim().split("\n");
    expect(lines).toHaveLength(1);
    const entry = JSON.parse(lines[0]);
    expect(entry.level).toBe("ERROR");
    expect(entry.service).toBe("web");
    expect(entry.error.message).toBe("rejected");
  });

  it("web-03 wraps non error rejection reason", () => {
    const result = runPreloaded("Promise.reject('plain')");
    expect(result.status).toBe(1);
    const lines = result.stdout.trim().split("\n");
    expect(lines).toHaveLength(1);
    const entry = JSON.parse(lines[0]);
    expect(entry.level).toBe("ERROR");
    expect(entry.service).toBe("web");
    expect(entry.error.message).toBe("plain");
  });
});
