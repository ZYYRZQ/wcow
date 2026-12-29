import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";
import { EventStream } from "@/components/EventStream";
import { EVENT_TYPES, type WcowEvent } from "@/lib/contracts/events";
import { createMockEvents } from "@/lib/mock/events";

// 每个用例结束后清理渲染出的 DOM，避免用例间相互影响
afterEach(cleanup);

describe("EventStream", () => {
  it("renders all six event type labels and seq 1..6", () => {
    const { container } = render(<EventStream events={createMockEvents()} />);

    // 应渲染六条事件项
    const items = container.querySelectorAll("[data-event-type]");
    expect(items).toHaveLength(6);

    // 六种事件类型文案与序号 1..6 均应可见
    for (const type of EVENT_TYPES) {
      expect(screen.getByText(type)).toBeInTheDocument();
    }
    for (const seq of ["1", "2", "3", "4", "5", "6"]) {
      expect(screen.getByText(seq)).toBeInTheDocument();
    }
  });

  it("renders unknown event types as 未知事件 without throwing", () => {
    // 构造契约外的未知事件类型，验证组件容错展示
    const unknownEvent = {
      schemaVersion: "1.0.0",
      eventId: "evt-unknown",
      taskId: "task-1",
      projectId: "project-1",
      agentId: null,
      seq: 1,
      type: "unknown.event",
      ts: "2026-01-01T00:00:00Z",
      payload: {},
    } as unknown as WcowEvent;

    expect(() => render(<EventStream events={[unknownEvent]} />)).not.toThrow();
    expect(screen.getByText("未知事件")).toBeInTheDocument();
  });

  it("sorts out-of-order events by seq ascending without mutating input", () => {
    // 将模拟事件倒序传入，验证组件内部排序且不修改原数组
    const events = [...createMockEvents()].reverse();
    const { container } = render(<EventStream events={events} />);

    const renderedTypes = Array.from(
      container.querySelectorAll("[data-event-type]"),
    ).map((item) => item.getAttribute("data-event-type"));

    // 渲染顺序应为正序，原数组仍保持倒序
    expect(renderedTypes).toEqual([...EVENT_TYPES]);
    expect(events.map((event) => event.seq)).toEqual([6, 5, 4, 3, 2, 1]);
  });

  it("renders an empty container for an empty event list", () => {
    const { container } = render(<EventStream events={[]} />);

    // 空列表仍应渲染外层容器，但没有任何事件项
    expect(container.firstChild).not.toBeNull();
    expect(container.querySelectorAll("[data-event-type]")).toHaveLength(0);
  });
});
