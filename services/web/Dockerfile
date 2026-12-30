# 多阶段构建：deps 安装依赖 -> builder 构建产物 -> runner 仅保留运行时所需文件
# 阶段一：安装 workspace 依赖
FROM node:24-alpine AS deps

WORKDIR /repo

# 安装指定版本的 pnpm，保证与仓库锁文件一致
RUN npm install -g pnpm@10.18.3

# 仅复制依赖清单与锁文件，充分利用 Docker 层缓存
COPY package.json pnpm-workspace.yaml pnpm-lock.yaml ./
COPY services/web/package.json ./services/web/package.json

# 严格按锁文件安装依赖，避免版本漂移
RUN pnpm install --frozen-lockfile

# 阶段二：构建 Next.js 应用
FROM node:24-alpine AS builder

WORKDIR /repo

RUN npm install -g pnpm@10.18.3

# 关闭 Next.js 遥测上报
ENV NEXT_TELEMETRY_DISABLED=1

# 复用 deps 阶段安装好的依赖，再复制完整源码
COPY --from=deps /repo/node_modules ./node_modules
COPY --from=deps /repo/services/web/node_modules ./services/web/node_modules
COPY package.json pnpm-workspace.yaml pnpm-lock.yaml ./
COPY services/web ./services/web

# 仅构建 wcow-web 包
RUN pnpm --filter wcow-web build

# 阶段三：最小化运行时镜像
FROM node:24-alpine AS runner

WORKDIR /app

# 生产模式运行，监听所有网卡与 3000 端口
ENV NODE_ENV=production
ENV HOSTNAME=0.0.0.0
ENV PORT=3000

# 复制 standalone 构建产物及静态资源
COPY --from=builder /repo/services/web/.next/standalone ./
COPY --from=builder /repo/services/web/.next/static ./services/web/.next/static
# 复制统一 JSON 日志包装模块到应用根目录
COPY --from=builder /repo/services/web/server-log-format.mjs ./server-log-format.mjs
COPY --from=builder /repo/services/web/server-logger.mjs ./server-logger.mjs

# 声明服务端口
EXPOSE 3000

# 启动 standalone 服务入口，并预加载统一 JSON 日志包装
CMD ["node", "--no-warnings", "--import", "./server-logger.mjs", "services/web/server.js"]
