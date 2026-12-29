/**
 * 事件契约类型定义（前端侧）。
 * 与 contracts/events 下的 JSON Schema 保持一致：
 * 六类事件、每类事件对应的负载结构，以及统一的事件信封字段。
 */

/**
 * 全部合法事件类型的只读元组，顺序与契约定义一致。
 * 通过 `as const` 保留字面量类型，供 `EventType` 推导使用。
 */
export const EVENT_TYPES = [
  "task.started",
  "agent.lifecycle",
  "tool.called",
  "tool.returned",
  "human.waiting",
  "task.finished",
] as const;

/** 事件类型联合类型，由 `EVENT_TYPES` 元组元素自动推导。 */
export type EventType = (typeof EVENT_TYPES)[number];

/** `task.started` 事件负载：任务启动时的触发方式与标题。 */
export interface TaskStartedPayload {
  /** 触发方式：手动触发或 Git 推送触发 */
  trigger: "manual" | "git_push";
  /** 任务标题 */
  title: string;
}

/** `agent.lifecycle` 事件负载：智能体启动/停止及其角色与可用工具。 */
export interface AgentLifecyclePayload {
  /** 智能体标识 */
  agentId: string;
  /** 生命周期动作：启动或停止 */
  action: "start" | "stop";
  /** 智能体承担的角色 */
  role: string;
  /** 该智能体可调用的工具列表 */
  tools: string[];
}

/** `tool.called` 事件负载：一次工具调用的开始信息。 */
export interface ToolCalledPayload {
  /** 发起调用的智能体标识 */
  agentId: string;
  /** 单次调用的唯一标识，用于与返回事件关联 */
  callId: string;
  /** 被调用的工具名称 */
  tool: string;
  /** 调用参数键值对 */
  arguments: Record<string, unknown>;
}

/** `tool.returned` 事件负载：一次工具调用的返回结果。 */
export interface ToolReturnedPayload {
  /** 发起调用的智能体标识 */
  agentId: string;
  /** 与 `tool.called` 对应的调用标识 */
  callId: string;
  /** 被调用的工具名称 */
  tool: string;
  /** 调用结果状态：成功或失败 */
  status: "ok" | "error";
  /** 调用耗时（毫秒） */
  durationMs: number;
  /** 失败时的错误信息，成功时为 null */
  error: string | null;
}

/** `human.waiting` 事件负载：智能体等待人工介入时的信息。 */
export interface HumanWaitingPayload {
  /** 等待人工处理的智能体标识 */
  agentId: string;
  /** 中断标识，用于后续恢复执行 */
  interruptId: string;
  /** 等待原因说明 */
  reason: string;
  /** 可选的决策项列表，无选项时为 null */
  options: string[] | null;
}

/** `task.finished` 事件负载：任务结束时的状态与摘要。 */
export interface TaskFinishedPayload {
  /** 任务结束状态：完成、失败或中止 */
  status: "completed" | "failed" | "aborted";
  /** 任务总耗时（毫秒） */
  durationMs: number;
  /** 任务结果摘要，无摘要时为 null */
  summary: string | null;
}

/** 事件类型到对应负载类型的映射表，供泛型约束与联合类型推导使用。 */
export interface EventPayloadMap {
  "task.started": TaskStartedPayload;
  "agent.lifecycle": AgentLifecyclePayload;
  "tool.called": ToolCalledPayload;
  "tool.returned": ToolReturnedPayload;
  "human.waiting": HumanWaitingPayload;
  "task.finished": TaskFinishedPayload;
}

/** 所有事件负载的联合类型。 */
export type EventPayload = EventPayloadMap[EventType];

/** 事件信封基础结构，泛型参数分别约束事件类型与负载类型。 */
export interface WcowEventBase<TType extends EventType, TPayload> {
  /** 契约版本号，用于兼容性校验 */
  schemaVersion: string;
  /** 事件唯一标识 */
  eventId: string;
  /** 事件所属任务标识 */
  taskId: string;
  /** 事件所属项目标识 */
  projectId: string;
  /** 事件关联的智能体标识，任务级事件为 null */
  agentId: string | null;
  /** 事件在任务内的递增序号，用于排序与去重 */
  seq: number;
  /** 事件类型 */
  type: TType;
  /** 事件发生时间（ISO 8601 字符串） */
  ts: string;
  /** 事件负载，结构由事件类型决定 */
  payload: TPayload;
}

/**
 * 完整事件联合类型。
 * 通过映射类型将每种事件类型与其对应的负载结构绑定，
 * 使按 `type` 收窄时 `payload` 类型也能同步收窄。
 */
export type WcowEvent = {
  [K in EventType]: WcowEventBase<K, EventPayloadMap[K]>;
}[EventType];
