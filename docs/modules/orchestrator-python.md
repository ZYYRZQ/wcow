# orchestrator-python 模块文档

> 对应代码目录：`services/orchestrator-python/`
> 最后核对日期：2026-12-30

## 1. 模块定位与职责边界

`orchestrator` 是 Python 编排服务（FastAPI），S1 阶段提供健康检查、链路追踪中间件与统一 JSON 日志，后续编排相关路由在此扩展。

- 负责：`/health` 健康检查；HTTP 中间件解析/生成追踪上下文、回写响应头、记录访问日志；根日志器统一 JSON 输出与 `WCOW_LOG_LEVEL` 级别控制。
- 不负责：任务编排算法（尚未实现）、直连 MCP 服务（架构约束要求必须经网关）、模型调用。
- 边界：仅依赖 FastAPI 与 uvicorn，不依赖网关或 MCP 服务实现。

## 2. 目录结构

```text
orchestrator-python/
├── Dockerfile                          # 多阶段构建，运行镜像仅含运行时依赖与源码
├── pyproject.toml                      # 包元数据、依赖组、ruff/mypy 配置
├── src/wcow_orchestrator/
│   ├── __init__.py
│   ├── __main__.py                     # uvicorn 启动入口（0.0.0.0:8000，关闭默认日志配置）
│   ├── app.py                          # create_app：FastAPI 应用、追踪中间件、/health
│   └── logging_setup.py                # TraceContext、resolve_trace、JsonFormatter、configure_logging、resolve_log_level
└── tests/
    ├── test_health.py
    └── test_logging.py
```

## 3. 关键入口与处理流程

- 启动入口 `__main__.py`：先 `configure_logging("orchestrator")`，再 `uvicorn.run(create_app(), host="0.0.0.0", port=8000, log_config=None, access_log=False)`。
- `configure_logging(service)`：清空 root 与第三方日志器（`uvicorn`、`uvicorn.error`、`uvicorn.access`、`fastmcp`、`httpx`）的 handler 并统一 propagate 到 root JSON Handler；启用 `logging.captureWarnings(True)`；读取 `WCOW_LOG_LEVEL` 解析级别设置 `root.setLevel`，非法值输出 WARN（回退 INFO），随后输出 INFO 日志“日志级别已生效: `<级别>`”。
- 请求流程：`create_app` 注册的 `trace_middleware` 解析 `X-Trace-Id`/`X-Trace-Step`，用 `ContextVar` 绑定上下文，回写同名响应头，按状态码记录访问日志（`request completed method=... path=... status=... durationMs=...`，5xx→ERROR、4xx→WARN、其余→INFO），异常时 `logger.exception` 记录后重抛，`finally` 重置上下文；`/health` 状态码小于 400 时不输出访问日志。
- `JsonFormatter`：输出 `timestamp`（固定 `+08:00` 毫秒）、`level`（`WARNING`→`WARN`、`CRITICAL`→`ERROR`）、`service`、可选 `traceId`+`step`、`logger`、`message`、可选结构化 `error`（`type`、`message`、`stack`），非标准属性写入根对象。

## 4. 配置项与环境变量

| 名称 | 默认值 | 作用 | 来源文件 |
| --- | --- | --- | --- |
| `WCOW_LOG_LEVEL` | `INFO` | 日志级别阈值，大小写不敏感，非法值回退 `INFO` | `logging_setup.py` |
| `WCOW_ENV` | `dev` | 运行环境标识 | `infra/compose/docker-compose.yml` |
| `TZ` | `Asia/Shanghai` | 容器时区 | `infra/compose/docker-compose.yml` |
| 监听端口 | `8000` | 硬编码在 `__main__.py` 的 `uvicorn.run(..., port=8000)` | `src/wcow_orchestrator/__main__.py` |

## 5. 依赖关系

- 运行时：`fastapi>=0.115`、`uvicorn>=0.30`。
- 开发/测试：`pytest>=8.0`、`httpx>=0.27`、`ruff>=0.6`、`mypy>=1.11`。
- 构建后端：`hatchling`，仅打包 `src/wcow_orchestrator`。
- 禁止依赖网关、MCP 服务实现。

## 6. 对外契约与接口

| 接口 | 方法 | 说明 |
| --- | --- | --- |
| `/health` | GET | 返回 `{"status":"ok","service":"orchestrator"}` |
| 任意请求 | 任意 | 响应头回写 `X-Trace-Id` 与 `X-Trace-Step` |

- 日志结构对应 `contracts/common/log.schema.json`，`service` 固定 `orchestrator`。
- 追踪规则对应 `docs/logging-spec.md` 第 3 节。

## 7. 日志与错误处理

- 全部日志经 root JSON Handler 输出到 stdout，`service` 字段由 `JsonFormatter(service)` 固定。
- 追踪上下文通过 `ContextVar` 绑定，未绑定时不输出 `traceId`/`step`。
- 请求异常记录一条带 `error` 对象的 ERROR 日志（`logger.exception`）后重抛，由上层处理。
- `WCOW_LOG_LEVEL` 非法时输出 WARN 并回退 INFO；启动时输出 INFO 生效级别。

## 8. 测试与门禁

- 测试文件：`tests/test_health.py`（健康检查）、`tests/test_logging.py`（JSON 字段、级别归一、异常对象、追踪头回写、级别阈值与回退）。
- 定向测试命令：

```bash
uv run --package wcow-orchestrator ruff check services/orchestrator-python
uv run --package wcow-orchestrator mypy services/orchestrator-python/src
uv run --package wcow-orchestrator pytest services/orchestrator-python/tests
```

## 9. 变更注意事项

- 修改追踪规则时同步 `logging_setup.py`、`app.py` 中间件与 `tests/test_logging.py`。
- `configure_logging` 必须在 `uvicorn.run` 之前调用，并保持 `log_config=None, access_log=False`，避免默认日志格式破坏 JSON 契约。
- Python 使用 ruff 与 mypy 严格检查，类型注解完整，公开函数带返回类型。
- 新增依赖需放入 `pyproject.toml` 并同步 `uv.lock`。

## 10. 关联文档

- [AGENTS.md](../../AGENTS.md)
- [docs/project-structure-spec.md](../project-structure-spec.md)
- [docs/logging-spec.md](../logging-spec.md)
- [docs/api-development-spec.md](../api-development-spec.md)
- 契约：`contracts/common/log.schema.json`
