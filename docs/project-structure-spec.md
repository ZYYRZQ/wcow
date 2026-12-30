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
│   ├── common/examples/
│   ├── mcp/tool.schema.json
│   ├── mcp/tools/*.json
│   ├── events/event-envelope.schema.json
│   ├── events/payloads/*.schema.json
│   ├── events/asyncapi.yaml
│   └── http/openapi.yaml
├── docs/                                  # SDD 规范文档
│   ├── logging-spec.md                    # 日志框架设计规范
│   └── modules/                           # 12 个模块详细文档
├── tools/repo-tools/                      # wcow-tools 契约/生成/卫生/冒烟/CI 监测工具
│   ├── src/wcow_tools/
│   └── tests/
├── services/
│   ├── platform-java/                     # Gradle 多项目
│   │   ├── platform-common/
│   │   ├── platform-app/
│   │   └── platform-gateway/
│   ├── mcp-code-go/
│   │   ├── cmd/mcp-code/main.go
│   │   └── internal/{contract,logging,server,tools}/
│   ├── mcp-intel-python/
│   ├── mcp-sandbox-rust/
│   │   ├── src/{main.rs,lib.rs,server.rs,logging.rs,stub.rs,contract/}
│   │   └── tests/
│   ├── orchestrator-python/
│   └── web/
│       ├── server-logger.mjs
│       ├── server-log-format.mjs
│       └── src/
├── infra/compose/                         # base/dev/test/prod compose 与 .env-*
├── infra/vector/vector.yaml               # Vector 采集与转发配置
├── infra/secrets/                         # 本地密钥目录（仅 .gitkeep 入库）
├── scripts/
│   ├── ci-local.sh                        # 本地模拟 CI（bash）
│   └── ci-local.ps1                       # 本地模拟 CI（PowerShell）
├── .githooks/pre-push                     # 推送后台触发 ci-watch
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
| `platform-common` | `com.wcow.platform.common`（`error`、`trace`、`logging`） |
| `platform-app` | `com.wcow.platform.app`（`health`、`logging`、`web`） |
| `platform-gateway` | `com.wcow.platform.gateway`（`config`、`contract`、`error`、`llm`、`logging`、`proxy`、`web`） |
| `mcp-code` | `wcow/mcp-code-go/internal/...`：`internal/logging`、`internal/server`、`internal/tools`、`internal/contract` |
| `mcp-intel` | `wcow_mcp_intel`：`app.py`、`middleware.py`、`stub.py`、`logging_setup.py`、`contract/`（`spec.py`、`tools_gen.py`） |
| `mcp-sandbox` | crate `wcow-mcp-sandbox`：`src/main.rs`、`src/lib.rs`、`src/logging.rs`、`src/stub.rs`、`src/server.rs`、`src/contract` |
| `orchestrator` | `wcow_orchestrator`：`app.py`、`logging_setup.py`、`__main__.py` |
| `repo-tools` | `wcow_tools` |
| `web` | `src/lib`、`src/components`、`src/app`；根目录 `server-logger.mjs`、`server-log-format.mjs`、`server-log-format.d.mts`，日志测试在 `src/lib/logging/` |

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
| `platform-common` | `src/test/java/com/wcow/platform/common/`（`trace/TraceContextDtoTest.java`） |
| `platform-app` | `src/test/java/com/wcow/platform/app/`（`HealthControllerTest`、`TraceIdFilterTest`、`GlobalExceptionHandlerTest`、`logging/JsonLogLayoutTest`） |
| `platform-gateway` | `src/test/java/com/wcow/platform/gateway/`、`src/test/java/com/wcow/platform/architecture/`（`ArchitectureTest`、`ErrorCodeContractTest`、`ToolCatalogContractTest`） |
| `mcp-code-go` | 与源码同包的 `*_test.go`：`internal/logging/logging_test.go`、`internal/server/server_test.go`、`internal/server/trace_test.go`、`internal/contract/contract_test.go` |
| `mcp-intel-python` | `tests/`（`test_health.py`、`test_logging.py`、`test_tools.py`、`test_contract.py`） |
| `mcp-sandbox-rust` | `src/logging.rs` 内 `#[cfg(test)]`、`src/server.rs` 内 `#[cfg(test)]`、`tests/`（`contract_test.rs`、`health_test.rs`、`main_error_test.rs`） |
| `orchestrator-python` | `tests/`（`test_health.py`、`test_logging.py`） |
| `repo-tools` | `tests/`、`tests/fixtures/`（`test_cli.py`、`test_contracts.py`、`test_stub_gen.py`、`test_hygiene.py`、`test_vector_config.py`） |
| `web` | `src/lib/logging/server-log-format.test.ts`、`src/lib/mock/events.test.ts`、`src/components/EventStream.test.tsx` |

## 6. ArchUnit 规则清单

1. `platform-common` 不依赖 `platform-app` 与 `platform-gateway`。
2. `platform-app` 不依赖 `platform-gateway`。
3. `platform-gateway` 不依赖 `platform-app`。
4. `ErrorCode` 枚举名称集合等于 `contracts/common/error.schema.json` 的 `code` 枚举。
5. `ToolCatalogGen.SERVICE_TOOLS` 与 `contracts/mcp/tools` 按 service 分组结果一致。

## 7. 编码约束

### 7.1 Java

- 记录数据载体类名以 `Dto` 结尾，禁止 `*View`、`*Result`、`*Command` 等后缀；异常载体 `ProxyResult` 为上游响应包装，不对外暴露。
- 全局 Jackson `ObjectMapper` 由 `GatewayConfig` 提供单一 Bean，生产代码禁止自行 `new ObjectMapper()`。
- 字符串去空白统一 `String#strip()`，禁止 `String#trim()`；字符串判空用 `org.springframework.util.StringUtils`，集合判空用 `org.springframework.util.CollectionUtils`。
- 禁止 `import static` 引入常量；常量以 `XxxConstant.NAME` 引用。
- 接口与类不得保留无引用接口；单一实现且无跨模块调用不建接口。
- 代码与注释禁止出现未定内容（`待确认`、`待补充`、`TODO`）。

### 7.2 其他语言

- Go：使用 `gofmt` 与 `golangci-lint` 默认规则，错误结构字段名固定 `code`、`message`、`traceId`、`retryable`。
- Python：使用 `ruff` 与 `mypy` 严格检查，类型注解完整，公开函数带返回类型。
- Rust：使用 2024 edition，`cargo fmt` 与 `clippy -D warnings` 零告警。
- TypeScript：严格模式，禁止 `any`，组件导出命名与文件名一致。

### 7.3 生成文件

- 生成文件（`tools_gen.go`、`tools_gen.py`、`tools_gen.rs`、`ToolCatalogGen.java`）禁止手工修改，统一由 `wcow-tools generate-stubs` 产出。
