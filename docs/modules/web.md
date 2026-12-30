# web 模块文档

> 对应代码目录：`services/web/`
> 最后核对日期：2026-12-30

## 1. 模块定位与职责边界

`web` 是 Next.js 16（App Router）前端服务，S1 阶段用模拟事件渲染六类事件流，并提供 Node 侧统一 JSON 日志包装。

- 负责：首页事件流渲染（`EventStream` 组件）、契约事件类型定义、模拟事件数据、服务端 `console` 日志 JSON 化与 `WCOW_LOG_LEVEL` 阈值过滤。
- 不负责：真实后端接口调用（当前使用模拟数据）、认证、编辑器功能。
- 边界：容器内仅接入 `wcow-edge` 网络，不直连后端服务实现代码。

## 2. 目录结构

```text
services/web/
├── Dockerfile                          # 多阶段构建：deps → builder → runner（standalone）
├── package.json                        # 脚本：dev/build/start/lint/typecheck/test
├── next.config.ts                      # output: "standalone"
├── vitest.config.ts                    # React 插件、@ 别名、jsdom 环境
├── vitest.setup.ts
├── eslint.config.mjs
├── tsconfig.json
├── server-log-format.mjs               # 日志格式化核心：formatTimestamp、formatLog、resolveLogLevel、shouldLog
├── server-log-format.d.mts             # 上述模块的类型声明
├── server-logger.mjs                   # 预加载模块：包装 console、捕获未处理异常、输出生效级别
└── src/
    ├── app/
    │   ├── layout.tsx                  # 根布局
    │   └── page.tsx                    # 首页，渲染模拟事件流
    ├── components/
    │   ├── EventStream.tsx             # 按 seq 排序渲染事件列表，data-event-type 标记类型
    │   └── EventStream.test.tsx
    └── lib/
        ├── contracts/events.ts         # 六类事件类型常量与事件类型定义
        ├── mock/
        │   ├── events.ts               # 模拟事件数据
        │   └── events.test.ts
        └── logging/
            └── server-log-format.test.ts
```

## 3. 关键入口与处理流程

- 启动方式：容器 CMD 为 `node --no-warnings --import ./server-logger.mjs services/web/server.js`，预加载日志模块后再启动 Next.js standalone 服务。
- `server-logger.mjs`：用 `Symbol.for` 标记防止重复包装；重写 `console.debug/info/log/warn/error` 为 `writeLog`；注册 `uncaughtException` 与 `unhandledRejection`（非 Error 原因包装为 Error）写 ERROR 日志后以退出码 1 结束；模块加载时解析 `WCOW_LOG_LEVEL`，非法值先输出 WARN 提示回退 INFO，再输出 INFO“日志级别已生效: `<级别>`”。
- `server-log-format.mjs`：`formatLog(level, args, now)` 生成符合日志契约的对象（固定 `service="web"`、`+08:00` 毫秒时间戳、级别归一、`util.format` 处理参数、首参为 Error 时附加 `error` 对象）；`resolveLogLevel(raw)` 解析环境变量；`shouldLog(level, threshold)` 判断阈值；`writeLog` 低于阈值时直接丢弃。
- 页面渲染：`src/app/page.tsx` 使用 `src/lib/mock/events.ts` 的模拟事件渲染 `EventStream`；`EventStream` 复制后按 `seq` 升序排序，未知事件类型显示“未知事件”。

## 4. 配置项与环境变量

| 名称 | 默认值 | 作用 | 来源文件 |
| --- | --- | --- | --- |
| `PORT` | `3000` | Next.js 监听端口 | `services/web/Dockerfile` |
| `HOSTNAME` | `0.0.0.0` | Next.js 监听地址 | `services/web/Dockerfile` |
| `NODE_ENV` | `production` | 生产模式运行 | `services/web/Dockerfile` |
| `WCOW_LOG_LEVEL` | `INFO` | 日志级别阈值，大小写不敏感，非法值回退 `INFO` | `server-log-format.mjs`、`server-logger.mjs` |
| `WCOW_ENV` | `dev` | 运行环境标识 | `infra/compose/docker-compose.yml` |
| `TZ` | `Asia/Shanghai` | 容器时区 | `infra/compose/docker-compose.yml` |
| `NEXT_TELEMETRY_DISABLED` | `1`（构建阶段） | 关闭 Next.js 遥测 | `services/web/Dockerfile` |

## 5. 依赖关系

- 运行时：`next 16.5.3`、`react 19.3.1`、`react-dom 19.3.1`。
- 开发/测试：`typescript`、`eslint`、`eslint-config-next`、`prettier`、`vitest`、`vite`、`@vitejs/plugin-react`、`jsdom`、`@testing-library/*`、`ajv`、`ajv-formats`、`@types/*`。
- 包管理器：pnpm 10（workspace 根 `pnpm-workspace.yaml`），命令统一经 `pnpm --filter wcow-web` 执行。

## 6. 对外契约与接口

- 首页 `/`：HTML 页面，渲染 6 个带 `data-event-type` 属性的节点（冒烟检查 `wcow-tools smoke-compose` 断言数量为 6）。
- 事件契约：六类事件 `task.started`、`agent.lifecycle`、`tool.called`、`tool.returned`、`human.waiting`、`task.finished`，对应 `contracts/events/event-envelope.schema.json` 与 `contracts/events/payloads/*.schema.json`，前端类型定义在 `src/lib/contracts/events.ts`。
- 日志契约：`contracts/common/log.schema.json`，`service` 固定 `web`。

## 7. 日志与错误处理

- `console` 方法映射：`debug`→DEBUG、`info`/`log`→INFO、`warn`→WARN、`error`→ERROR；级别名称大小写不敏感。
- 低于 `WCOW_LOG_LEVEL` 阈值的日志不输出；默认 INFO 时 DEBUG 被过滤，ERROR 始终输出。
- 未捕获异常与未处理 Promise 拒绝输出单条 ERROR JSON（含 `error.type`、`error.message`、`error.stack` 可为 null）后退出码 1。
- 日志直接写 `process.stdout`，避免触发包装后的 `console` 递归。

## 8. 测试与门禁

- 测试文件：`src/lib/logging/server-log-format.test.ts`（时间戳、级别归一、Error 序列化、预加载行为、阈值过滤与非法值回退）、`src/lib/mock/events.test.ts`、`src/components/EventStream.test.tsx`。
- 定向测试命令：

```bash
pnpm --filter wcow-web lint
pnpm --filter wcow-web typecheck
pnpm --filter wcow-web test
pnpm --filter wcow-web build
```

## 9. 变更注意事项

- TypeScript 严格模式，禁止 `any`；组件导出命名与文件名一致。
- 修改 `server-logger.mjs` 启动输出会影响预加载相关测试（`w02`、`web-01`~`web-03`），需同步更新断言。
- Docker 镜像需同时复制 `server-logger.mjs` 与 `server-log-format.mjs` 到应用根目录。
- 事件类型变更必须同步 `contracts/events/` 与前端类型定义。

## 10. 关联文档

- [AGENTS.md](../../AGENTS.md)
- [docs/project-structure-spec.md](../project-structure-spec.md)
- [docs/logging-spec.md](../logging-spec.md)
- [docs/contract-spec.md](../contract-spec.md)
- 契约：`contracts/events/event-envelope.schema.json`、`contracts/common/log.schema.json`
