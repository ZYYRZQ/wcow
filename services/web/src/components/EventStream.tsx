import { EVENT_TYPES, type WcowEvent } from "@/lib/contracts/events";

// 已知事件类型集合，用于渲染时识别契约外的事件类型
const KNOWN_EVENT_TYPES: readonly string[] = EVENT_TYPES;

/**
 * 事件流列表组件。
 * 按 `seq` 升序展示事件，每条事件显示类型与序号；
 * 契约外的未知事件类型统一显示为“未知事件”，避免渲染异常。
 *
 * @param events 待展示的事件列表，组件内部会复制后排序，不修改原数组
 */
export function EventStream({ events }: { events: WcowEvent[] }) {
  // 复制一份后按序号升序排序，避免直接修改传入的 props 数组
  const sorted = [...events].sort((a, b) => a.seq - b.seq);

  return (
    <ul data-testid="event-stream">
      {sorted.map((event) => (
        // 使用 eventId 作为 key，data-event-type 便于测试与样式定位
        <li key={event.eventId} data-event-type={event.type}>
          <span>
            {KNOWN_EVENT_TYPES.includes(event.type) ? event.type : "未知事件"}
          </span>
          <span>{event.seq}</span>
        </li>
      ))}
    </ul>
  );
}
