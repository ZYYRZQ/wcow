import { EventStream } from "@/components/EventStream";
import { createMockEvents } from "@/lib/mock/events";

/**
 * 首页组件。
 * 当前使用模拟事件数据渲染事件流列表，后续可替换为真实接口数据。
 */
export default function Page() {
  return (
    <main>
      <h1>Wcow</h1>
      {/* 传入模拟事件，由 EventStream 负责排序与展示 */}
      <EventStream events={createMockEvents()} />
    </main>
  );
}
