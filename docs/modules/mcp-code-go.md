# mcp-code-go 模块文档

> 对应代码目录：`services/mcp-code-go/`
> 最后核对日期：2026-12-30

## 1. 模块定位与职责边界

`mcp-code` 是 Go 代码检索 MCP 服务，基于官方 MCP Go SDK 提供 Streamable HTTP 端点，S1 阶段按契约注册 6 个工具并统一返回 `NOT_IMPLEMENTED` 桩错误，同时提供统一 JSON 日志与追踪中间件。

- 负责：MCP 协议服务（仅支持协议版本 `2025-11-25`）、`/healthz` 健康检查、工具桩错误、JSON 日志构造与 `WCOW_LOG_LEVEL` 级别控制、追踪头解析与访问日志。
- 不负责：真实代码检索/文件读写实现（尚未实现）、鉴权、持久化。
- 边界：仅加入 `wcow-internal` 网络，不发布宿主机端口，由网关代理访问。

## 2. 目录结构

```text
mcp-code-go/
├── Dockerfile
├── go.mod
├── go.sum
├── cmd/mcp-code/main.go                # 服务入口：日志初始化、监听地址、路由注册
└── internal/
    ├── contract/
    │   ├── spec.go                     # ToolSpec 结构定义
    │   ├── tools_gen.go                # 由 wcow-tools generate-stubs 生成，禁止手工修改
    │   └── contract_test.go            # 生成清单与契约一致性测试
    ├── logging/
    │   ├── logging.go                  # New、ResolveLevel、slog JSON Handler、traceHandler、StdLogWriter
    │   ├── trace.go                    # TraceContext、WithTrace、TraceFromContext、ResolveTrace、NewTraceID
    │   └── logging_test.go
    ├── server/
    │   ├── server.go                   # New、Handler、HealthHandler
    │   ├── trace.go                    # TraceMiddleware、statusRecorder
    │   ├── server_test.go
    │   └── trace_test.go
    └── tools/
        ├── error.go                    # ErrorDto、stubError、newTraceID
        └── stub.go                     # Register：按契约注册桩工具
```

## 3. 关键入口与处理流程

- 启动入口 `cmd/mcp-code/main.go`：读取 `WCOW_LOG_LEVEL` 经 `logging.ResolveLevel` 解析；`logging.New("mcp-code")` 创建日志器并设置默认 logger 与标准库 `log` 输出；非法值先 WARN 提示回退 INFO，再 INFO 输出“日志级别已生效”（`effectiveLevel` 字段）；读取 `WCOW_MCP_CODE_ADDR`（默认 `:9101`）；注册 `/mcp`（`server.Handler(server.New())`）与 `/healthz`；以 `server.TraceMiddleware(mux)` 包装路由并启动 `http.Server`。
- `server.New()`：创建 `mcp.NewServer`，声明 `SupportedProtocolVersions: ["2025-11-25"]`，并调用 `tools.Register(server, contract.Tools)` 注册契约工具。
- `server.Handler`：使用 `mcp.NewStreamableHTTPHandler` 包装 MCP 服务端为 HTTP 处理器。
- `logging.New(service)`：创建 `slog.LevelVar` 并按 `WCOW_LOG_LEVEL` 设置阈值，`slog.NewJSONHandler` 通过 `ReplaceAttr` 将 `time`/`level`/`msg` 改写为 `timestamp`/`level`/`message`；`traceHandler` 追加 `service` 字段并在 context 带追踪上下文时追加 `traceId` 与 `step`。
- `TraceMiddleware`：解析或生成 `X-Trace-Id`（32 位无连字符 UUID）与 `X-Trace-Step`（非法或 <=0 归一为 1），回写响应头并记录访问日志；`/healthz` 状态码小于 400 时不输出访问日志。

## 4. 配置项与环境变量

| 名称 | 默认值 | 作用 | 来源文件 |
| --- | --- | --- | --- |
| `WCOW_MCP_CODE_ADDR` | `:9101` | HTTP 监听地址 | `cmd/mcp-code/main.go` |
| `WCOW_LOG_LEVEL` | `INFO` | 日志级别阈值，大小写不敏感，非法值回退 `INFO` | `internal/logging/logging.go` |
| `WCOW_ENV` | `dev` | 运行环境标识 | `infra/compose/docker-compose.yml` |
| `TZ` | `Asia/Shanghai` | 容器时区 | `infra/compose/docker-compose.yml` |

## 5. 依赖关系

- 运行时：Go 1.25 标准库 + `github.com/modelcontextprotocol/go-sdk v1.9.1`（传递依赖见 `go.mod`）。
- 测试：标准库 `testing`。
- 禁止依赖其他 MCP 服务与平台服务。

## 6. 对外契约与接口

| 接口 | 方法 | 说明 |
| --- | --- | --- |
| `/mcp` | POST | MCP Streamable HTTP 端点，仅支持协议版本 `2025-11-25` |
| `/healthz` | GET | 返回 `{"status":"ok","service":"mcp-code"}` |

- 工具清单来自 `contracts/mcp/tools/*.json`（service=`mcp-code` 共 6 个），经 `tools_gen.go` 生成。
- 工具错误结构字段 `code`、`message`、`traceId`、`retryable`（`internal/tools/error.go` 的 `ErrorDto`）。
- 日志结构对应 `contracts/common/log.schema.json`，`service` 固定 `mcp-code`。

## 7. 日志与错误处理

- 全部日志输出 stdout 单行 JSON，时间戳固定 `+08:00` 毫秒格式；`slog` 默认字段已重命名，不输出 `env`。
- 标准库 `log` 与 `http.Server.ErrorLog` 通过 `StdLogWriter` 包装为单条 JSON：`http: panic serving` 开头记 ERROR，其余记 INFO，空白输入跳过。
- 工具桩错误 `stubError` 返回 `NOT_IMPLEMENTED`、`retryable=false`，`traceId` 为 32 位十六进制（随机源失败回退 `trace-unavailable`）。
- 追踪解析规则与契约一致：非法 step 归一为 1。

## 8. 测试与门禁

- 测试文件：`internal/logging/logging_test.go`（字段格式、追踪字段、级别解析与阈值过滤、标准库适配）、`internal/server/server_test.go`、`internal/server/trace_test.go`、`internal/contract/contract_test.go`。
- 定向测试命令：

```bash
cd services/mcp-code-go && gofmt -l . && go vet ./... && go test ./...
```

## 9. 变更注意事项

- 修改 `contracts/mcp/tools/*.json` 后必须执行 `wcow-tools generate-stubs` 重新生成 `internal/contract/tools_gen.go`，禁止手工修改。
- 代码需通过 `gofmt` 与 `golangci-lint` 默认规则（CI 使用 golangci-lint v2.16.0）。
- 日志字段名禁止与契约字段冲突（如自定义字段不得命名为 `level`）。
- 错误结构字段名固定 `code`、`message`、`traceId`、`retryable`。

## 10. 关联文档

- [AGENTS.md](../../AGENTS.md)
- [docs/project-structure-spec.md](../project-structure-spec.md)
- [docs/logging-spec.md](../logging-spec.md)
- [docs/contract-spec.md](../contract-spec.md)
- 契约：`contracts/mcp/tools/read_file.json`、`search_code.json`、`list_tree.json`、`write_file.json`、`parse_diff.json`、`chunk_code.json`
