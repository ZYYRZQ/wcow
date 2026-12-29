import { fileURLToPath } from "node:url";
import react from "@vitejs/plugin-react";
import { defineConfig } from "vitest/config";

/**
 * Vitest 测试配置。
 * - 启用 React 插件以支持 JSX/TSX 测试
 * - 配置 `@` 路径别名指向 src 目录，与 tsconfig 保持一致
 * - 测试环境使用 jsdom，并加载 vitest.setup.ts 中的全局初始化
 */
export default defineConfig({
  plugins: [react()],
  resolve: {
    alias: {
      "@": fileURLToPath(new URL("./src", import.meta.url)),
    },
  },
  test: {
    environment: "jsdom",
    setupFiles: ["./vitest.setup.ts"],
  },
});
