# 项目结构与模块划分规范

## 1. 目录结构

```text
wcow/
├── AGENTS.md
├── pyproject.toml                         # uv workspace 根
├── pnpm-workspace.yaml                    # pnpm workspace 根
├── package.json                           # 根私有包 wcow
├── contracts/                             # 冻结契约
│   ├── common/error.schema.json
│   ├── common/log.schema.json
│   ├── mcp/tool.schema.json
│   ├── mcp/tools/*.json
│   ├── events/event-envelope.schema.json
│   ├── events/payloads/*.schema.json
│   ├── events/asyncapi.yaml
│   └── http/openapi.yaml
├── docs/                                  # SDD 规范文档
├── tools/repo-tools/                      # wcow-tools 契约/生成/卫生/冒烟工具
│   ├── src/wcow_tools/
│   └── tests/
├── services/
│   ├── platform-java/                     # Gradle 多项目
│   │   ├── platform-common/
│   │   ├── platform-app/
│   │   └── platform-gateway/
│   ├── mcp-code-go/
│   ├── mcp-intel-python/
│   ├── mcp-sandbox-rust/
│   ├── orchestrator-python/
│   └── web/
├── infra/compose/                         # base/dev/test/prod compose
├── infra/vector/vector.yaml               # Vector 采集与转发配置
├── infra/secrets/                         # 本地密钥目录（内容不入库）
└── .github/workflows/ci.yml
```

## 2. 服务边界

| 服务 | 语言 | 端口 | 职责 |
| --- | --- | --- | --- |
| `platform-app` | Java | 8080 | 平台业务入口，健康检查与统一错误处理 |
| `platform-gateway` | Java | 8081 | `/mcp/{service}` 代理、错误归一化、`/mcp/llm` 协议桩 |
| `orchestrator` | Python | 8000 | 任务编排，只暴露 `/health`，不直连 MCP |
| `mcp-code` | Go | 9101 | 代码检索 MCP 工具清单与 stub |
| `mcp-intel` | Python | 9102 | 代码理解 MCP 工具清单与 stub |
| `mcp-sandbox` | Rust | 9103 | 沙箱执行 MCP 工具清单与 stub |
| `web` | Next.js | 3000 | 前端事件流渲染 |

- 编排层不直连 MCP，必须经网关。
- MCP 三服务仅加入内部网络，不映射宿主机端口。
- 模型调用统一经网关 `/mcp/llm` 的 `llm_chat`。

## 3. 模块与包命名

| 模块 | 根包 / 模块路径 |
| --- | --- |
| `platform-common` | `com.wcow.platform.common` |
| `platform-app` | `com.wcow.platform.app` |
| `platform-gateway` | `com.wcow.platform.gateway` |
| `mcp-code` | `wcow/mcp-code-go/internal/...` |
| `mcp-intel` | `wcow_mcp_intel` |
| `mcp-sandbox` | crate `wcow-mcp-sandbox`，`src/contract`、`src/stub.rs`、`src/server.rs` |
| `orchestrator` | `wcow_orchestrator` |
| `repo-tools` | `wcow_tools` |
| `web` | `src/lib`、`src/components`、`src/app` |

## 4. 依赖方向

| 模块 | 允许依赖 | 禁止依赖 |
| --- | --- | --- |
| `platform-common` | JDK、JUnit（测试） | `platform-app`、`platform-gateway` |
| `platform-app` | `platform-common`、Spring MVC | `platform-gateway` |
| `platform-gateway` | `platform-common`、Spring WebFlux | `platform-app`（测试依赖 `platform-app` 仅用于 ArchUnit 扫描） |
| `orchestrator` | FastAPI、uvicorn | 网关、MCP 服务 |
| `mcp-*` | 各自 SDK | 其他 MCP 服务、平台服务 |
| `web` | Next.js、React | 后端服务实现代码 |

```text
platform-app ──> platform-common <── platform-gateway
```

## 5. 测试目录

| 模块 | 测试目录 |
| --- | --- |
| `platform-common` | `src/test/java/com/wcow/platform/common/` |
| `platform-app` | `src/test/java/com/wcow/platform/app/` |
| `platform-gateway` | `src/test/java/com/wcow/platform/gateway/`、`src/test/java/com/wcow/platform/architecture/` |
| `mcp-code-go` | 与源码同包的 `*_test.go` |
| `mcp-intel-python` | `tests/` |
| `mcp-sandbox-rust` | `src/server.rs` 内 `#[cfg(test)]`、`tests/` |
| `orchestrator-python` | `tests/` |
| `repo-tools` | `tests/`、`tests/fixtures/` |
| `web` | 与组件同目录的 `*.test.ts(x)` |

## 6. ArchUnit 规则清单

1. `platform-common` 不依赖 `platform-app` 与 `platform-gateway`。
2. `platform-app` 不依赖 `platform-gateway`。
3. `platform-gateway` 不依赖 `platform-app`。
4. `ErrorCode` 枚举名称集合等于 `contracts/common/error.schema.json` 的 `code` 枚举。
5. `ToolCatalogGen.SERVICE_TOOLS` 与 `contracts/mcp/tools` 按 service 分组结果一致。
