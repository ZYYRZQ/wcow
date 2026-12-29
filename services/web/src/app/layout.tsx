import type { Metadata } from "next";
import type { ReactNode } from "react";

/** 站点元数据，供 Next.js App Router 注入到页面 head。 */
export const metadata: Metadata = {
  title: "Wcow",
};

/**
 * 根布局组件，包裹所有页面。
 *
 * @param children 子页面内容
 */
export default function RootLayout({ children }: { children: ReactNode }) {
  return (
    // 站点语言固定为简体中文
    <html lang="zh-CN">
      <body>{children}</body>
    </html>
  );
}
