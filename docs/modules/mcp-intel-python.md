# mcp-intel-python 模块文档

> 对应代码目录：`services/mcp-intel-python/`
> 最后核对日期：2026-12-30

## 1. 模块定位与职责边界

`mcp-intel` 是 Python 智能检索 MCP 服务（FastAPI/FastMCP），S1 阶段按契约生成工具清单并统一返回 `NOT_IMPLEMENTED` 桩错误，同时提供追踪中间件与统一 JSON 日志。

- 负责：暴露 `summarize_code`、`rerank`、`static_scan` 三个 MCP 工具（桩实现）；`/healthz` 健康检查；`MCP-Protocol-Version` 校验由 MCP SDK 完成，追踪中间件负责头解析与访问日志。
- 不负责：真实代码理解/检索算法（尚未实现）、鉴权、持久化。
- 边界：不依赖其他 MCP 服务或平台服务，仅加入 `wcow-internal` 网络，由网关代理访问。

## 2. 目录结构

```text
mcp-intel-python/
├── Dockerfile
├── pyproject.toml                          # 包元数据、依赖组、ruff/mypy/pytest 配置
├── src/wcow_mcp_intel/
│   ├── __init__.py
│   ├── __main__.py                         # uvicorn 启动入口（0.0.0.0:9102，挂载追踪中间件）
│   ├── app.py                              # build_server：FastMCP 装配、桩工具注册、/healthz
│   ├── middleware.py                       # TraceLogMiddleware：追踪头解析、响应头回写、访问日志
│   ├── stub.py                             # error_dto / stub_tool：统一 NOT_IMPLEMENTED 错误
│   ├── logging_setup.py                    # TraceContext、JsonFormatter、configure_logging、resolve_log_level
│   └── contract/
│       ├── __init__.py
│       ├── spec.py                         # ToolSpec 数据类
│       └── tools_gen.py                    # 由 wcow-tools generate-stubs 生成，禁止手工修改
└── tests/
    ├── test_contract.py
    ├── test_health.py
    ├── test_logging.py
    └── test_tools.py
```

## 3. 关键入口与处理流程

- 启动入口 `__main__.py`：先 `configure_logging("mcp-intel")`，再用 `build_server().http_app(middleware=[Middleware(TraceLogMiddleware)])` 构建应用，最后 `uvicorn.run(app, host="0.0.0.0", port=9102, log_config=None, access_log=False)`。
- `build_server`：创建 `FastMCP("mcp-intel")`，遍历 `contract.tools_gen.TOOL_SPECS`，以 `FunctionTool(name, description, parameters=input_schema, fn=stub_tool(name))` 注册工具，并挂载 `GET /healthz` 返回 `{"status":"ok","service":"mcp-intel"}`。
- `stub_tool(name)`：调用即抛出 `ToolError`，消息体为 `error_dto(name)` 的 JSON（`code=NOT_IMPLEMENTED`、`message="<tool> is not implemented"`、`traceId` 为 32 位随机十六进制、`retryable=false`、`details=null`）。
- `TraceLogMiddleware`：解析 `X-Trace-Id`/`X-Trace-Step`、绑定上下文、回写响应头、记录访问日志、异常记录后重抛、`finally` 重置上下文；`/healthz` 状态码小于 400 时不输出访问日志。
- `logging_setup`：与 orchestrator 同结构的 `JsonFormatter`、`ContextVar`、`captureWarnings(True)`、`resolve_log_level` 与启动生效级别输出。

## 4. 配置项与环境变量

| 名称 | 默认值 | 作用 | 来源文件 |
| --- | --- | --- | --- |
| `WCOW_LOG_LEVEL` | `INFO` | 日志级别阈值，非法值回退 `INFO` | `logging_setup.py` |
| `WCOW_CONTRACTS_DIR` | 无 | 仅测试使用：覆盖契约根目录，指向仓库 `contracts/` | `tests/test_contract.py` 等 |
| `WCOW_ENV` | `dev` | 运行环境标识 | `infra/compose/docker-compose.yml` |
| `TZ` | `Asia/Shanghai` | 容器时区 | `infra/compose/docker-compose.yml` |
| 监听端口 | `9102` | 硬编码在 `__main__.py` 的 `uvicorn.run(..., port=9102)` | `src/wcow_mcp_intel/__main__.py` |

## 5. 依赖关系

- 运行时：`fastmcp>=2,<3`、`uvicorn>=0.30`。
- 开发/测试：`pytest>=8.0`、`pytest-asyncio>=0.24`、`ruff>=0.6`、`mypy>=1.11`。
- 构建后端：`hatchling`，仅打包 `src/wcow_mcp_intel`。
- 禁止依赖其他 MCP 服务与平台服务。

## 6. 对外契约与接口

| 接口 | 方法 | 说明 |
| --- | --- | --- |
| `/mcp` | POST | MCP Streamable HTTP 端点（FastMCP 提供），协议版本 `2025-11-25` |
| `/healthz` | GET | 返回 `{"status":"ok","service":"mcp-intel"}` |

- 工具清单来自 `contracts/mcp/tools/*.json`（service=`mcp-intel` 共 3 个），经 `tools_gen.py` 生成。
- 工具错误载体字段 `code`、`message`、`traceId`、`retryable`、`details`，对应 `contracts/common/error.schema.json`。
- 日志结构对应 `contracts/common/log.schema.json`，`service` 固定 `mcp-intel`。

## 7. 日志与错误处理

- 日志经 root JSON Handler 输出 stdout；`TraceLogMiddleware` 按状态码映射访问日志级别（5xx ERROR、4xx WARN、其余 INFO）。
- 工具调用失败返回 MCP 工具级错误（`ToolError`，`isError=true`），错误文本为 `ErrorDto` JSON。
- `WCOW_LOG_LEVEL` 非法时输出 WARN 回退 INFO，启动时输出 INFO 生效级别。

## 8. 测试与门禁

- 测试文件：`tests/test_contract.py`（生成清单与契约一致）、`tests/test_health.py`、`tests/test_tools.py`（工具列表与桩错误）、`tests/test_logging.py`（中间件与日志）。
- 定向测试命令：

```bash
uv run --package wcow-mcp-intel ruff check services/mcp-intel-python
uv run --package wcow-mcp-intel mypy services/mcp-intel-python/src
uv run --package wcow-mcp-intel pytest services/mcp-intel-python/tests
```

## 9. 变更注意事项

- 修改 `contracts/mcp/tools/*.json` 后必须执行 `wcow-tools generate-stubs` 重新生成 `contract/tools_gen.py`，禁止手工修改生成文件。
- 新增工具需同时更新契约、生成文件与测试断言。
- `pyproject.toml` 中 `[tool.pytest.ini_options] asyncio_mode = "auto"` 使异步用例自动运行。
- Python 使用 ruff 与 mypy 严格检查，公开函数带返回类型。

## 10. 关联文档

- [AGENTS.md](../../AGENTS.md)
- [docs/project-structure-spec.md](../project-structure-spec.md)
- [docs/logging-spec.md](../logging-spec.md)
- [docs/contract-spec.md](../contract-spec.md)
- 契约：`contracts/mcp/tools/summarize_code.json`、`rerank.json`、`static_scan.json`、`contracts/common/log.schema.json`
