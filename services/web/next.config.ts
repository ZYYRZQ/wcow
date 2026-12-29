import type { NextConfig } from "next";

/**
 * Next.js 配置。
 * 使用 standalone 输出模式，便于在 Docker 中以最小运行时镜像启动
 * （构建产物位于 .next/standalone，启动入口为 server.js）。
 */
const nextConfig: NextConfig = {
  output: "standalone",
};

export default nextConfig;
