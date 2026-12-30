# mcp-sandbox-rust 模块文档

> 对应代码目录：`services/mcp-sandbox-rust/`
> 最后核对日期：2026-12-30

## 1. 模块定位与职责边界

`mcp-sandbox` 是 Rust 沙箱执行 MCP 服务，基于 rmcp 与 axum 提供 Streamable HTTP 端点，S1 阶段按契约注册 `run_test` 与 `get_coverage` 两个工具并统一返回 `NOT_IMPLEMENTED` 桩错误，同时提供统一 JSON 日志与追踪中间件。

- 负责：MCP 协议服务（仅支持协议版本 `2025-11-25`）、`/healthz` 健康检查、工具桩错误、`tracing-subscriber` 自定义 JSON 格式化、`WCOW_LOG_LEVEL` 级别过滤、追踪头解析与访问日志。
- 不负责：真实沙箱执行引擎（尚未实现）、鉴权、持久化。
- 边界：仅加入 `wcow-internal` 网络，不发布宿主机端口，由网关代理访问。

## 2. 目录结构

```text
mcp-sandbox-rust/
├── Cargo.toml                          # 依赖与特性（tracing-subscriber 启用 json、env-filter）
├── Cargo.lock
├── Dockerfile
├── rust-toolchain.toml
├── src/
│   ├── main.rs                         # 入口：init_logging、run、失败 log_error 并退出码 1
│   ├── lib.rs                          # 模块导出：contract、logging、server、stub
│   ├── logging.rs                      # TraceContext、resolve_trace、init_logging、JsonLogFormatter、trace_middleware、内置 #[cfg(test)]
│   ├── server.rs                       # SandboxServer、router、健康检查、内置 #[cfg(test)]
│   ├── stub.rs                         # stub_error：统一 NOT_IMPLEMENTED 错误 JSON
│   └── contract/
│       ├── mod.rs
│       ├── spec.rs                     # ToolSpec 结构
│       └── tools_gen.rs                # 由 wcow-tools generate-stubs 生成，禁止手工修改
└── tests/
    ├── contract_test.rs                # 生成清单与契约一致性
    ├── health_test.rs                  # /healthz 返回 200 与预期 JSON
    └── main_error_test.rs              # 非法监听地址输出 JSON 错误并以退出码 1 结束
```

## 3. 关键入口与处理流程

- 启动入口 `main.rs`：先 `init_logging("mcp-sandbox")`，再执行 `run()`；`run` 读取 `WCOW_MCP_SANDBOX_ADDR`（默认 `0.0.0.0:9103`），绑定 TCP 监听并记录 `mcp-sandbox listening` 日志，随后 `axum::serve(listener, server::router())`；失败时 `log_error("mcp-sandbox failed", &error)` 输出单条 ERROR JSON 并以退出码 1 结束。
- `init_logging(service)`：通过 `resolve_log_filter` 解析级别（`WCOW_LOG_LEVEL` > `RUST_LOG` > `info`），构建 `EnvFilter`，注册 stdout Subscriber 与 `JsonLogFormatter`，安装 panic hook；`WCOW_LOG_LEVEL` 非法时输出 WARN 回退 INFO，随后输出 INFO 日志“日志级别已生效”（`effectiveLevel` 字段）。
- `server::router()`：创建 `LocalSessionManager`，配置 `allowed_hosts`（`localhost`、`127.0.0.1`、`::1`、`mcp-sandbox`），挂载 `/mcp`（Streamable HTTP 服务）、`/healthz`，并统一挂载 `trace_middleware`。
- `SandboxServer`：`list_tools_result` 按 `contract::tools_gen::TOOLS` 构造工具列表；`call_tool_result` 统一返回 `CallToolResult::error` 与 `stub_error(name)` 文本；`supported_protocol_versions` 仅返回 `2025-11-25`。
- `trace_middleware`：解析 `X-Trace-Id`/`X-Trace-Step`，在 `tokio::task_local! TRACE` 作用域内执行下游，回写响应头，按状态码记录访问日志（5xx ERROR、4xx WARN、其余 INFO）；`/healthz` 状态码小于 400 时不输出访问日志。

## 4. 配置项与环境变量

| 名称 | 默认值 | 作用 | 来源文件 |
| --- | --- | --- | --- |
| `WCOW_MCP_SANDBOX_ADDR` | `0.0.0.0:9103` | HTTP 监听地址 | `src/main.rs` |
| `WCOW_LOG_LEVEL` | `INFO` | 日志级别阈值（优先级最高），大小写不敏感，非法值回退 `INFO` | `src/logging.rs` |
| `RUST_LOG` | `info` | `WCOW_LOG_LEVEL` 未设置时的回退过滤指令 | `src/logging.rs` |
| `WCOW_ENV` | `dev` | 运行环境标识 | `infra/compose/docker-compose.yml` |
| `TZ` | `Asia/Shanghai` | 容器时区 | `infra/compose/docker-compose.yml` |

## 5. 依赖关系

- 运行时：`axum 0.8`、`rmcp 3.17.0`（`server`、`transport-streamable-http-server`）、`tokio 1`（`full`）、`serde_json 1`、`chrono 0.4`、`tracing 0.1`、`tracing-subscriber 0.3`（`json`、`env-filter`）、`uuid 1`（`v4`）。
- 测试：Rust 内置测试框架 + `tokio` 测试宏。
- 禁止依赖其他 MCP 服务与平台服务。

## 6. 对外契约与接口

| 接口 | 方法 | 说明 |
| --- | --- | --- |
| `/mcp` | POST | MCP Streamable HTTP 端点，仅支持协议版本 `2025-11-25` |
| `/healthz` | GET | 返回 `{"status":"ok","service":"mcp-sandbox"}` |

- 工具清单来自 `contracts/mcp/tools/*.json`（service=`mcp-sandbox` 共 2 个：`run_test`、`get_coverage`），经 `tools_gen.rs` 生成。
- 工具错误 JSON 字段 `code`、`message`、`traceId`、`retryable`；`traceId` 由纳秒时间戳与进程内自增序号拼接（`src/stub.rs`）。
- 日志结构对应 `contracts/common/log.schema.json`，`service` 固定 `mcp-sandbox`。

## 7. 日志与错误处理

- `JsonLogFormatter` 输出 `timestamp`（固定 `+08:00` 毫秒）、`level`（`TRACE` 归一为 `DEBUG`）、`service`、可选 `traceId`+`step`、`logger`、`message`、可选 `error`（`type`、`message`）与附加字段。
- panic hook 将 panic 信息通过 tracing 输出为 ERROR JSON（`message="panic"`，`error.message` 与 `panic` 字段包含 panic 内容）。
- `log_error` 输出带 `error` 对象的单条 ERROR JSON。
- 请求失败由中间件记录 ERROR/WARN，服务启动失败由 `main.rs` 记录 ERROR 并以退出码 1 结束。

## 8. 测试与门禁

- 测试文件：`src/logging.rs` 内 `#[cfg(test)]`（字段格式、追踪字段、panic hook、级别解析优先级与阈值过滤）、`src/server.rs` 内 `#[cfg(test)]`（工具列表、工具调用、协议版本、追踪头）、`tests/contract_test.rs`、`tests/health_test.rs`、`tests/main_error_test.rs`。
- 定向测试命令：

```bash
cd services/mcp-sandbox-rust && cargo fmt --check && cargo clippy --all-targets -- -D warnings && cargo test
```

## 9. 变更注意事项

- 修改 `contracts/mcp/tools/*.json` 后必须执行 `wcow-tools generate-stubs` 重新生成 `src/contract/tools_gen.rs`，禁止手工修改。
- `RUST_LOG` 回退优先级必须在 `docs/logging-spec.md` 与代码中保持一致（`WCOW_LOG_LEVEL` > `RUST_LOG` > `info`）。
- 使用 2024 edition，`cargo fmt` 与 `clippy -D warnings` 必须零告警。
- 自定义日志字段不得命名为 `level`、`message`、`error`，避免与契约字段冲突。
- `main_error_test.rs` 断言启动时输出两行（生效级别 INFO + 绑定失败 ERROR），修改启动日志需同步更新测试。

## 10. 关联文档

- [AGENTS.md](../../AGENTS.md)
- [docs/project-structure-spec.md](../project-structure-spec.md)
- [docs/logging-spec.md](../logging-spec.md)
- [docs/contract-spec.md](../contract-spec.md)
- 契约：`contracts/mcp/tools/run_test.json`、`get_coverage.json`、`contracts/common/log.schema.json`
