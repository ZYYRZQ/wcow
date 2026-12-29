import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import Ajv2020 from "ajv/dist/2020.js";
import addFormats from "ajv-formats";
import { describe, expect, it } from "vitest";
import { EVENT_TYPES, type EventType } from "@/lib/contracts/events";
import { createMockEvents } from "@/lib/mock/events";

/**
 * 解析契约目录（contracts）的绝对路径。
 * 依次尝试：环境变量 WCOW_CONTRACTS_DIR、相对当前工作目录的 ../../contracts、
 * 以及从当前文件向上逐级查找。找不到时抛出错误。
 */
function resolveContractsDir(): string {
  // 优先使用显式指定的契约目录
  const fromEnv = process.env.WCOW_CONTRACTS_DIR;
  if (fromEnv) {
    return path.resolve(fromEnv);
  }

  // 在 services/web 目录下运行测试时，仓库根目录的 contracts 位于上两级
  const cwdCandidate = path.resolve(process.cwd(), "../../contracts");
  if (fs.existsSync(path.join(cwdCandidate, "mcp", "tools"))) {
    return cwdCandidate;
  }

  // 兜底：从当前测试文件所在目录逐级向上查找包含 contracts/mcp/tools 的目录
  let current = path.dirname(fileURLToPath(import.meta.url));
  while (true) {
    const candidate = path.join(current, "contracts");
    if (fs.existsSync(path.join(candidate, "mcp", "tools"))) {
      return candidate;
    }
    const parent = path.dirname(current);
    // 已到达文件系统根目录仍未找到
    if (parent === current) {
      break;
    }
    current = parent;
  }

  throw new Error("contracts directory not found");
}

const contractsDir = resolveContractsDir();

// 事件类型到对应负载 Schema 文件名的映射
const PAYLOAD_SCHEMA_FILES: Record<EventType, string> = {
  "task.started": "task-started.schema.json",
  "agent.lifecycle": "agent-lifecycle.schema.json",
  "tool.called": "tool-called.schema.json",
  "tool.returned": "tool-returned.schema.json",
  "human.waiting": "human-waiting.schema.json",
  "task.finished": "task-finished.schema.json",
};

/** 读取并解析 JSON 文件，返回对象。 */
function readJson(filePath: string): object {
  return JSON.parse(fs.readFileSync(filePath, "utf8")) as object;
}

describe("createMockEvents", () => {
  it("returns six events covering the six event types with seq 1..6", () => {
    const events = createMockEvents();

    // 数量、类型顺序与序号应完整覆盖六类事件
    expect(events).toHaveLength(6);
    expect(events.map((event) => event.type)).toEqual([...EVENT_TYPES]);
    expect(events.map((event) => event.seq)).toEqual([1, 2, 3, 4, 5, 6]);
    expect(events.map((event) => event.eventId)).toEqual([
      "evt-1",
      "evt-2",
      "evt-3",
      "evt-4",
      "evt-5",
      "evt-6",
    ]);
    // 所有事件应共享同一任务、项目与契约版本
    expect(
      events.every(
        (event) =>
          event.taskId === "task-1" &&
          event.projectId === "project-1" &&
          event.schemaVersion === "1.0.0",
      ),
    ).toBe(true);
    // 任务级事件（首尾两条）不关联智能体
    expect(events[0]?.agentId).toBeNull();
    expect(events[5]?.agentId).toBeNull();
  });

  it("validates each event against the contract envelope and payload schemas", () => {
    // 使用 Ajv 2020-12 方言并按契约 Schema 校验模拟数据
    const ajv = new Ajv2020({ allErrors: true, strict: false });
    addFormats(ajv);

    // 编译事件信封 Schema
    const validateEnvelope = ajv.compile(
      readJson(path.join(contractsDir, "events", "event-envelope.schema.json")),
    );

    for (const event of createMockEvents()) {
      // 校验事件信封字段
      const envelopeValid = validateEnvelope(event);
      expect(envelopeValid, JSON.stringify(validateEnvelope.errors)).toBe(true);

      // 按事件类型找到对应负载 Schema 并校验负载
      const schemaFile = PAYLOAD_SCHEMA_FILES[event.type];
      expect(schemaFile).toBeDefined();

      const validatePayload = ajv.compile(
        readJson(
          path.join(contractsDir, "events", "payloads", schemaFile),
        ),
      );
      const payloadValid = validatePayload(event.payload);
      expect(payloadValid, JSON.stringify(validatePayload.errors)).toBe(true);
    }
  });
});
