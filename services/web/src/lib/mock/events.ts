import type { WcowEvent } from "@/lib/contracts/events";

/**
 * 生成演示/测试用的模拟事件列表。
 * 返回六条事件，依次覆盖六种事件类型，`seq` 为 1..6，
 * 负载字段满足 contracts/events 下的契约 Schema。
 */
export function createMockEvents(): WcowEvent[] {
  return [
    // 任务启动：手动触发，无关联智能体
    {
      schemaVersion: "1.0.0",
      eventId: "evt-1",
      taskId: "task-1",
      projectId: "project-1",
      agentId: null,
      seq: 1,
      type: "task.started",
      ts: "2026-01-01T00:00:00Z",
      payload: {
        trigger: "manual",
        title: "Fix login bug",
      },
    },
    // 智能体生命周期：coder 角色启动，声明可用的读写工具
    {
      schemaVersion: "1.0.0",
      eventId: "evt-2",
      taskId: "task-1",
      projectId: "project-1",
      agentId: "agent-1",
      seq: 2,
      type: "agent.lifecycle",
      ts: "2026-01-01T00:00:01Z",
      payload: {
        agentId: "agent-1",
        action: "start",
        role: "coder",
        tools: ["read_file", "write_file"],
      },
    },
    // 工具调用开始：通过 callId 与后续返回事件配对
    {
      schemaVersion: "1.0.0",
      eventId: "evt-3",
      taskId: "task-1",
      projectId: "project-1",
      agentId: "agent-1",
      seq: 3,
      type: "tool.called",
      ts: "2026-01-01T00:00:02Z",
      payload: {
        agentId: "agent-1",
        callId: "call-1",
        tool: "read_file",
        arguments: {
          project_id: "project-1",
          path: "src/main.py",
        },
      },
    },
    // 工具调用返回：成功，耗时 120ms，无错误信息
    {
      schemaVersion: "1.0.0",
      eventId: "evt-4",
      taskId: "task-1",
      projectId: "project-1",
      agentId: "agent-1",
      seq: 4,
      type: "tool.returned",
      ts: "2026-01-01T00:00:03Z",
      payload: {
        agentId: "agent-1",
        callId: "call-1",
        tool: "read_file",
        status: "ok",
        durationMs: 120,
        error: null,
      },
    },
    // 等待人工确认：提供 approve / reject 两个决策项
    {
      schemaVersion: "1.0.0",
      eventId: "evt-5",
      taskId: "task-1",
      projectId: "project-1",
      agentId: "agent-1",
      seq: 5,
      type: "human.waiting",
      ts: "2026-01-01T00:00:04Z",
      payload: {
        agentId: "agent-1",
        interruptId: "interrupt-1",
        reason: "Approve patch",
        options: ["approve", "reject"],
      },
    },
    // 任务结束：成功完成，无关联智能体
    {
      schemaVersion: "1.0.0",
      eventId: "evt-6",
      taskId: "task-1",
      projectId: "project-1",
      agentId: null,
      seq: 6,
      type: "task.finished",
      ts: "2026-01-01T00:00:05Z",
      payload: {
        status: "completed",
        durationMs: 5000,
        summary: "Patch applied",
      },
    },
  ];
}
