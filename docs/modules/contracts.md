# contracts 模块文档

> 对应代码目录：`contracts/`
> 最后核对日期：2026-12-31

## 1. 模块定位与职责边界

`contracts` 存放四组冻结契约（统一错误与日志、MCP 工具、事件流、HTTP OpenAPI），是跨语言服务与前端共同遵守的接口定义来源。

- 负责：错误结构、日志结构、MCP 工具描述符、事件信封与六类载荷、HTTP OpenAPI 文档及其示例。
- 不负责：业务实现、代码生成（由 `wcow-tools generate-stubs` 完成）、契约校验逻辑（在 `tools/repo-tools/src/wcow_tools/contracts.py`）。
- 边界：契约变更必须遵循版本规则并同步生成文件与各服务契约测试。

## 2. 目录结构

```text
contracts/
├── common/
│   ├── error.schema.json               # MCP ErrorDto 结构，code 枚举 19 项，additionalProperties=false
│   ├── error-message.schema.json       # HTTP ErrorMessageDto 结构，仅 message 字段，additionalProperties=false
│   ├── log.schema.json                 # 统一 JSON 日志结构，level 四级、service 六值
│   └── examples/
│       ├── errors.json                 # 错误码全覆盖样例
│       └── logs.json                   # 6 服务、trace/无 trace/error/附加字段样例
├── mcp/
│   ├── tool.schema.json                # 工具描述符元 schema
│   └── tools/                          # 12 个工具描述符
│       ├── read_file.json
│       ├── search_code.json
│       ├── list_tree.json
│       ├── write_file.json
│       ├── parse_diff.json
│       ├── chunk_code.json
│       ├── summarize_code.json
│       ├── rerank.json
│       ├── static_scan.json
│       ├── run_test.json
│       ├── get_coverage.json
│       └── llm_chat.json
├── events/
│   ├── event-envelope.schema.json      # 事件信封（schemaVersion、seq、taskId、type、payload 等）
│   ├── payloads/                       # 六类事件载荷 schema
│   │   ├── task-started.schema.json
│   │   ├── agent-lifecycle.schema.json
│   │   ├── tool-called.schema.json
│   │   ├── tool-returned.schema.json
│   │   ├── human-waiting.schema.json
│   │   └── task-finished.schema.json
│   ├── examples/                       # 六类事件样例
│   └── asyncapi.yaml                   # AsyncAPI 3.0.0，频道 events.stream
└── http/
    └── openapi.yaml                    # OpenAPI 3.1.2，servers 含 http://localhost:8080
```

## 3. 关键入口与处理流程

- 校验入口：`uv run --package wcow-repo-tools wcow-tools check-contracts`，依次校验工具、错误、事件、日志、AsyncAPI、OpenAPI 六类规则，失败时 stderr 输出错误并返回 1。
- 生成入口：`uv run --package wcow-repo-tools wcow-tools generate-stubs` 由 `contracts/mcp/tools/*.json` 生成四份工具清单（Go、Python、Rust 工具规格与 Java 网关工具目录 + `llm_chat` 描述符）；`--check` 只校验一致性不写盘。
- 工具契约规则：文件名必须等于 `name`，工具名全局唯一，`service` 仅允许 `mcp-code`、`mcp-intel`、`mcp-sandbox`、`gateway`。
- OpenAPI 规则：路径必须以 `/api` 开头（`/api/mcp` 前缀除外），资源段小写 kebab-case 且使用复数（`current`、`health` 例外），静态资源段最多两层，禁止动词段；受保护操作（未声明 `security: []`）必须声明 `Authorization` 请求头参数；POST 需声明 201/202 且带 `Location` 头，DELETE 需声明 204/202，`/api/**` 的 4xx/5xx 响应必须引用 `common/error-message.schema.json` 且 `/api/mcp/**` 必须引用 `common/error.schema.json`，4xx/5xx 错误响应媒体类型仅允许 `application/json`，PATCH 请求体媒体类型必须为 `application/merge-patch+json` 且 2xx 仅允许 `204`、`204` 不得声明响应体（`refreshCurrentSession` 例外），DELETE 2xx 不得声明响应体，POST `201`/`202` 不得声明响应体（仅 `createSession`、`createInvitation` 例外），单资源详情 GET 必须声明 304 与 ETag 响应头，携带 `Idempotency-Key` 的 POST 必须声明 422 响应，每个操作必须有 `operationId`、`tags`、`summary`、2xx 与 501 响应。

## 4. 配置项与环境变量

| 名称 | 默认值 | 作用 | 来源文件 |
| --- | --- | --- | --- |
| `WCOW_CONTRACTS_DIR` | `<repo>/contracts` | 覆盖契约根目录（测试与工具使用） | `tools/repo-tools/src/wcow_tools/cli.py` |
| `schemaVersion`（契约字段） | 见各契约文件 | 契约版本声明，变更时递增 | `contracts/events/event-envelope.schema.json` 等 |

## 5. 依赖关系

- 被依赖方：`platform-java`（错误码与工具目录一致性）、三个 MCP 服务（工具清单）、`web`（事件类型）、`repo-tools`（校验与生成）。
- 契约文件本身无运行时依赖，均为 JSON Schema、JSON 样例与 YAML 文档。

## 6. 对外契约与接口

- MCP 错误结构 `ErrorDto`：必填 `code`、`message`、`traceId`、`retryable`，可选 `details`；`code` 枚举与 `ErrorCode.java`、`contracts.py` `ERROR_CODES` 一致（19 项）。
- HTTP 错误结构 `ErrorMessageDto`：仅含 `message` 字段，媒体类型 `application/json`，`traceId` 由 `X-Trace-Id` 响应头回写；`/api/mcp/**` 错误响应仍使用 `ErrorDto`。
- 日志结构：必填 `timestamp`、`level`、`service`、`message`；可选 `logger`、成对的 `traceId`+`step`、`error`；禁止 `env` 字段；`service` 枚举 6 个业务服务。
- MCP 工具：12 个描述符按服务分组——`mcp-code` 6 个、`mcp-intel` 3 个、`mcp-sandbox` 2 个、`gateway` 1 个（`llm_chat`）。
- 事件：六类 `task.started`、`agent.lifecycle`、`tool.called`、`tool.returned`、`human.waiting`、`task.finished`，信封携带 `schemaVersion` 与单调递增 `seq`。
- HTTP：`contracts/http/openapi.yaml` 声明平台 REST 接口，未实现接口统一声明 501。

## 7. 日志与错误处理

- 日志契约样例 `contracts/common/examples/logs.json` 必须覆盖 6 个 service、带 trace、无 trace、带 error 对象、带附加字段四类场景。
- 错误样例 `contracts/common/examples/errors.json` 必须覆盖全部错误码，且 `retryable` 与错误码表一致。
- 契约校验失败会阻断 CI 的 `contracts` job。

## 8. 测试与门禁

- 契约测试：`tools/repo-tools/tests/test_contracts.py`、`tools/repo-tools/tests/test_stub_gen.py`；Java 侧 `ErrorCodeContractTest`、`ToolCatalogContractTest`；Go/Python/Rust 各自的 `contract_test`。
- 定向命令：

```bash
uv run --package wcow-repo-tools wcow-tools check-contracts
uv run --package wcow-repo-tools wcow-tools generate-stubs --check
uv run --package wcow-repo-tools pytest tools/repo-tools/tests
```

## 9. 变更注意事项

- 契约冻结后变更必须递增 `schemaVersion`，执行 `wcow-tools generate-stubs` 重新生成四份工具清单，并同步更新各服务契约测试与 `docs/contract-spec.md`。
- `error.schema.json` 与 `error-message.schema.json` 设置 `additionalProperties: false`，新增字段或错误码需同步对应 schema、示例、Java `ErrorDto`/`ErrorMessageDto`/`ErrorCode` 与 `contracts.py`。
- 新增日志 service 需同步 `log.schema.json`、日志样例、`vector.yaml` 的 `allowed` 白名单、`contracts.py` 的 `LOG_SERVICES` 与 `docs/logging-spec.md`。
- 新增工具需保证文件名与 `name` 一致，并更新工具数量相关断言（`smoke.py` 的 6/3/2 基线）。

## 10. 关联文档

- [AGENTS.md](../../AGENTS.md)
- [docs/contract-spec.md](../contract-spec.md)
- [docs/logging-spec.md](../logging-spec.md)
- 契约文件：`contracts/common/*.schema.json`、`contracts/mcp/tool.schema.json`、`contracts/events/*.schema.json`、`contracts/http/openapi.yaml`
