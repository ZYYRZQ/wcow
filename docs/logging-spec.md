# 日志框架设计规范

## 1. 总体架构

```text
6 个业务服务（stdout 单行 JSON）
        │
        ▼
Docker json-file 驱动（max-size=10m，max-file=3）
        │  docker_logs 源，仅采集 label wcow.service 存在的容器
        ▼
Vector 0.64.0（infra/vector/vector.yaml）
  parse_wcow_logs（VRL remap）
    ├─ 服务白名单校验，非白名单直接 abort
    ├─ parse_json 成功：以业务 JSON 为根对象，覆盖 service，附加 containerName
    └─ parse_json 失败：生成 level=ERROR、parseError=true 的 fallback 结构
        │  HTTP sink：POST /api/default/wcow-logs/_multi，newline_delimited JSON
        ▼
OpenObserve v1.3.0（stream 实际名 wcow_logs）
  Parquet 列式存储 + zstd 压缩，保留 7 天，数据目录 ${WCOW_LOG_DIR}/openobserve
        │
        ▼
OpenObserve UI / HTTP 查询 API（按时间或 traceId+step 检索）
```

- 服务自身不写日志文件，只向 stdout 输出单行 JSON；容器运行时负责首层落盘与轮转。
- 宿主机与全部 11 个容器统一 `TZ=Asia/Shanghai`，宿主机开启 NTP，保证时间轴一致。
- 查询时间路线按 `timestamp` 浏览；业务路线按 `traceId` 过滤后按 `step`、`timestamp` 升序还原调用顺序。
- OpenObserve 会把 stream 名与字段名归一为小写，实际查询使用 `wcow_logs` 与 `traceid`。

## 2. 日志契约

契约文件：`contracts/common/log.schema.json`，样例：`contracts/common/examples/logs.json`。

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `timestamp` | 是 | 打印时刻生成，格式 `yyyy-MM-dd'T'HH:mm:ss.SSS+08:00` |
| `level` | 是 | 仅允许 `DEBUG`、`INFO`、`WARN`、`ERROR` |
| `service` | 是 | 仅允许 `platform-app`、`orchestrator`、`mcp-code`、`mcp-intel`、`mcp-sandbox`、`web` |
| `message` | 是 | 非空字符串，访问日志使用固定摘要格式 |
| `logger` | 否 | 产生日志的类名、模块名或日志器名 |
| `traceId` | 否 | 与 `step` 成对出现，非空字符串 |
| `step` | 否 | 与 `traceId` 成对出现，正整数（JSON 数字） |
| `error` | 否 | 对象，必填 `type`、`message`，可选 `stack`；`stack` 可为字符串或 null |
| 其他字段 | 否 | 允许附加业务字段，如 `method`、`path`、`status`、`durationMs`、`containerName`、`parseError` |

- 禁止输出 `env` 字段。
- `traceId` 与 `step` 使用 `dependentRequired` 强制成对，单独出现视为契约违规。
- 样例必须覆盖 6 个服务、带 trace、无 trace、error 对象与附加字段场景，由 `wcow-tools check-contracts` 校验。
- 日志级别使用规则见 `docs/engineering-spec.md` 第 6.1 节。

## 3. 链路追踪规则

- 请求头：`X-Trace-Id` 携带链路标识，`X-Trace-Step` 携带业务步骤序号。
- 入口解析：`X-Trace-Id` 去除首尾空白后为空则生成去除连字符的 UUID v4（32 位十六进制）；`X-Trace-Step` 解析失败、为空、为 0、为负数或超出 long 范围时归一为 1。
- 上下文绑定：Web/HTTP 服务在请求进入时绑定追踪上下文，响应头回写同值 `X-Trace-Id`、`X-Trace-Step`；请求结束清理上下文。
- 下游传播：`platform-app` 调用上游 MCP 服务时透传 `X-Trace-Id`，并将 `X-Trace-Step` 设为当前 step + 1。
- 错误响应：HTTP 错误响应体仅 `message`，`traceId` 由 `X-Trace-Id` 响应头回写；MCP `ErrorDto.traceId` 与当前请求 `traceId` 一致；平台异常处理器优先读取请求上下文，缺失时兜底生成去除连字符的 UUID 与 step=1。
- 访问日志：固定消息格式 `request completed method=<METHOD> path=<PATH> status=<STATUS> durationMs=<MS>`；状态码 `>=500` 记 ERROR，`400-499` 记 WARN，其余记 INFO。
- 健康检查请求：`platform-app` 的 `/api/health`、`/api/actuator/health`，`orchestrator` 的 `/health`，`mcp-intel`、`mcp-code`、`mcp-sandbox` 的 `/healthz` 在状态码小于 400 时不输出访问日志，避免容器探针日志噪声；异常状态仍保留访问日志。
- 错误日志：未捕获异常与上游错误使用带 `error` 对象的 ERROR 日志，且带当前 `traceId` 与 `step`。

## 4. 各服务实现结构

### 4.1 platform-app（Java / Log4j2 / Reactor）

| 组件 | 位置 | 职责 |
| --- | --- | --- |
| 启动入口 | `services/platform-java/src/main/java/com/wcow/platform/PlatformApplication.java` | 调用 `LogLevelResolver.apply()` 解析 `WCOW_LOG_LEVEL`，非法值输出 WARN，再输出生效级别并启动应用 |
| 公共追踪模型 | `services/platform-java/src/main/java/com/wcow/platform/common/trace/TraceConstant.java`、`TraceContextDto.java` | 定义请求头名、属性键、ThreadContext 键、默认 step 与追踪记录 |
| JSON 布局 | `services/platform-java/src/main/java/com/wcow/platform/logging/JsonLogLayout.java` | 输出固定顺序字段，读取 ThreadContext 的 traceId/step，异常转为 error 对象，service 固定 `platform-app` |
| 日志配置 | `services/platform-java/src/main/resources/log4j2-spring.yaml` | Console Appender 使用 `JsonLogLayout service="platform-app"`；插件注册由 `log4j-core` annotationProcessor 生成，不使用 `packages` 扫描 |
| 追踪过滤器 | `services/platform-java/src/main/java/com/wcow/platform/web/TraceContextWebFilter.java` | 最高优先级 WebFilter，解析/生成追踪上下文，写 exchange 属性与响应头，`doFinally` 记录访问日志 |
| 日志上下文助手 | `services/platform-java/src/main/java/com/wcow/platform/logging/TraceContextLog.java` | Reactor 回调中显式 put/clear ThreadContext，避免线程切换丢上下文 |
| 异常处理 | `services/platform-java/src/main/java/com/wcow/platform/web/PlatformExceptionHandler.java` | 统一异常处理，从请求上下文回填 `X-Trace-Id` 响应头与日志 traceId；4xx 不额外记录 ERROR，5xx 与未预期异常记录带 traceId、step、error 的 ERROR 日志 |
| 代理转发 | `services/platform-java/src/main/java/com/wcow/platform/gateway/proxy/McpProxyClient.java` | 转发上游时附加 `X-Trace-Id` 与 `step + 1` |
| 代理控制器 | `services/platform-java/src/main/java/com/wcow/platform/gateway/proxy/McpProxyController.java` | 读取 exchange 追踪上下文，错误响应与错误日志使用同 traceId |
| 错误归一 | `services/platform-java/src/main/java/com/wcow/platform/gateway/error/McpErrorNormalizer.java` | 全部归一化方法接收 traceId，禁止内部随机生成 |
| LLM 工具 | `services/platform-java/src/main/java/com/wcow/platform/gateway/llm/LlmToolController.java` | JSON-RPC 错误与 `tools/call` 错误载体回填请求 traceId |
| 构建约束 | 根 `build.gradle` | 全局排除 Logback 与 `spring-boot-starter-logging`，引入 `spring-boot-starter-log4j2` 与支持 YAML 配置的 `com.fasterxml.jackson.dataformat:jackson-dataformat-yaml` |
| 启动输出 | `services/platform-java/src/main/resources/application.yml` | `spring.main.banner-mode: off`，避免非 JSON 启动横幅 |

### 4.2 orchestrator（Python / FastAPI）

| 组件 | 位置 | 职责 |
| --- | --- | --- |
| 日志与追踪基础 | `src/wcow_orchestrator/logging_setup.py` | `TraceContext`、`resolve_trace`、ContextVar 绑定/重置、`JsonFormatter`、`configure_logging` |
| 中间件 | `src/wcow_orchestrator/app.py` | HTTP 中间件解析请求头、绑定上下文、回写响应头、记录访问日志、异常记录 error 后重抛、finally 重置 |
| 启动入口 | `src/wcow_orchestrator/__main__.py` | 先 `configure_logging("orchestrator")`，再 `uvicorn.run(..., log_config=None, access_log=False)` |

- `configure_logging` 清空 root 与 uvicorn/fastmcp/httpx 日志器 handler，统一 propagate 到 root JSON Handler。
- 调用 `logging.captureWarnings(True)`，Python `warnings` 经 `py.warnings` 日志器进入 root JSON Handler。
- `JsonFormatter` 输出公共字段，ContextVar 存在时追加 `traceId`、`step`；异常记录输出结构化 `error`；`LogRecord` 非标准属性写入根对象。

### 4.3 mcp-intel（Python / FastMCP）

| 组件 | 位置 | 职责 |
| --- | --- | --- |
| 日志与追踪基础 | `src/wcow_mcp_intel/logging_setup.py` | 与 orchestrator 同结构的 `JsonFormatter`、ContextVar、`captureWarnings(True)` |
| 中间件 | `src/wcow_mcp_intel/middleware.py` | `TraceLogMiddleware(BaseHTTPMiddleware)` 完成解析、绑定、响应头回写、访问日志与异常日志 |
| 启动入口 | `src/wcow_mcp_intel/__main__.py` | `build_server().http_app(middleware=[Middleware(TraceLogMiddleware)])` 后以 uvicorn 启动，关闭默认日志配置与访问日志 |
| 依赖声明 | `services/mcp-intel-python/pyproject.toml` | 声明 `uvicorn>=0.30` 运行时依赖 |

### 4.4 mcp-code（Go / log/slog）

| 组件 | 位置 | 职责 |
| --- | --- | --- |
| 日志器构造 | `internal/logging/logging.go` | `New(service)` 基于 `slog.NewJSONHandler`，`ReplaceAttr` 重命名 time/level/msg 并格式化 +08:00 时间戳与级别 |
| 追踪 Handler | `internal/logging/logging.go` | `traceHandler` 追加 service 字段，从 context 读取追踪上下文追加 traceId 与数字 step |
| 追踪上下文 | `internal/logging/trace.go` | `TraceContext`、`WithTrace`、`TraceFromContext`、`ResolveTrace`、`NewTraceID` |
| 标准库适配 | `internal/logging/logging.go` | `StdLogWriter` 将每次 `Write` 合并为单条单行 JSON，`http: panic serving` 开头记 ERROR，其余记 INFO，空白输入跳过 |
| HTTP 中间件 | `internal/server/trace.go` | `statusRecorder` 记录状态码，`TraceMiddleware` 解析/生成上下文、回写响应头、记录访问日志 |
| 服务入口 | `cmd/mcp-code/main.go` | 初始化日志器，设置 `slog.Default` 与 `http.Server.ErrorLog`，挂载追踪中间件 |

### 4.5 mcp-sandbox（Rust / tracing）

| 组件 | 位置 | 职责 |
| --- | --- | --- |
| 追踪上下文 | `src/logging.rs` | `TraceContext`、`tokio::task_local! TRACE`、`resolve_trace`、`TRACE.scope` 绑定 |
| JSON 格式化器 | `src/logging.rs` | `JsonLogFormatter` 实现 `FormatEvent`，`FieldVisitor` 收集 message、error 与附加字段，`normalize_level` 归一 TRACE 为 DEBUG |
| 初始化 | `src/logging.rs` | `init_logging` 注册 stdout Subscriber、EnvFilter 并安装 panic hook；`log_error` 统一输出带 error 对象的 ERROR JSON 日志 |
| 中间件 | `src/logging.rs` | `trace_middleware` 在任务局部作用域内调用下游、回写响应头、按状态码记录访问日志 |
| 路由接入 | `src/server.rs` | `router()` 通过 `axum::middleware::from_fn(trace_middleware)` 统一挂载 |
| 服务入口 | `src/main.rs` | 先 `init_logging("mcp-sandbox")`，再由 `run()` 绑定地址、输出监听地址并启动 axum 服务；失败经 `log_error` 输出单条 ERROR JSON 后退出码 1 |

### 4.6 web（Node.js / Next.js standalone）

| 组件 | 位置 | 职责 |
| --- | --- | --- |
| 格式化函数 | `server-log-format.mjs` | `formatTimestamp` 生成 +08:00 毫秒时间戳；`formatLog` 归一级别、用 `node:util.format` 生成 message、首参为 Error 时输出 error 对象 |
| console 包装 | `server-logger.mjs` | 通过 Symbol 防止重复包装，重写 debug/info/log/warn/error 输出单行 JSON；注册 `uncaughtException` 与 `unhandledRejection`，以 ERROR JSON 输出后退出码 1，非 Error 拒绝原因包装为 Error |
| 容器镜像 | `services/web/Dockerfile` | 复制两个 mjs 到应用根目录，CMD 使用 `node --import ./server-logger.mjs services/web/server.js` |

### 4.7 日志级别配置位置与优先级

| 服务 | 配置位置 | 解析入口 | 优先级与默认值 |
| --- | --- | --- | --- |
| platform-app | `log4j2-spring.yaml` Root 级别引用 `${sys:wcow.log.level:-INFO}` | `PlatformApplication.main` 调用 `LogLevelResolver.apply()` | `WCOW_LOG_LEVEL`，未设置或非法回退 `INFO` |
| orchestrator | `logging_setup.py` 的 `configure_logging` 设置 root 级别 | `resolve_log_level` | 同上 |
| mcp-intel | `logging_setup.py` 的 `configure_logging` 设置 root 级别 | `resolve_log_level` | 同上 |
| mcp-code | `internal/logging/logging.go` 的 `New` 使用 `slog.LevelVar` | `ResolveLevel` | 同上 |
| mcp-sandbox | `src/logging.rs` 的 `init_logging` 构建 `EnvFilter` | `resolve_log_filter_from` | `WCOW_LOG_LEVEL` > `RUST_LOG` > `info`；`WCOW_LOG_LEVEL` 非法回退 `INFO` |
| web | `server-logger.mjs` 模块加载时解析阈值 | `server-log-format.mjs` 的 `resolveLogLevel`/`shouldLog` | `WCOW_LOG_LEVEL`，未设置或非法回退 `INFO` |

- 统一规则：`WCOW_LOG_LEVEL` 大小写不敏感，允许 `DEBUG`/`INFO`/`WARN`/`ERROR`；未设置默认 `INFO`；非法值回退 `INFO` 并输出一条 WARN；服务启动时输出一条 INFO 日志说明当前生效级别（`effectiveLevel` 字段或写在消息中）。
- 阈值过滤：低于生效级别的日志不输出，统一由各服务日志框架或包装层过滤，业务代码禁止硬编码切换级别。
- 环境变量注入：Compose 中 6 个业务服务 `environment` 均配置 `WCOW_LOG_LEVEL: ${WCOW_LOG_LEVEL:-INFO}`，默认值来源 `infra/compose/.env-*`。

## 5. 采集与存储配置

| 项 | 配置 | 说明 |
| --- | --- | --- |
| 采集范围 | compose 中 6 个业务服务的 `labels.wcow.service` | 仅业务服务带标签，中间件与日志服务不采集 |
| Vector 配置 | `infra/vector/vector.yaml` | `docker_logs` 源 → `parse_wcow_logs` remap → `openobserve_logs` HTTP sink |
| 白名单 | remap 内 `allowed` 数组 | 与 `log.schema.json` 的 service 枚举及 6 个业务服务一致，非白名单 abort |
| fallback | parse_json 失败分支 | 输出 `timestamp`、`level=ERROR`、`service`、`message`、`parseError=true`，有容器名时附 `containerName` |
| Sink 编码 | `encoding.codec=json`、`framing.method=newline_delimited` | 每行一个 JSON 对象 |
| Sink 地址 | `POST http://openobserve:5080/api/default/wcow-logs/_multi` | OpenObserve `_json` 不接受 NDJSON，`_multi` 接收多行 JSON |
| Sink 认证 | Basic，`${ZO_ROOT_USER_EMAIL}` / `${ZO_ROOT_USER_PASSWORD}` | 变量来自 `infra/secrets/openobserve.env`；Vector 0.64 需设置 `VECTOR_DANGEROUSLY_ALLOW_ENV_VAR_INTERPOLATION=true` 才启用插值 |
| Sink 缓冲 | `buffer.type=disk`、`max_size=268435488`、`when_full=drop_newest` | 数据目录 `${WCOW_LOG_DIR}/vector`，写满丢弃最新事件 |
| OpenObserve | 镜像 `openobserve/openobserve:v1.3.0` | 数据目录 `${WCOW_LOG_DIR}/openobserve`；`ZO_COMPACT_DATA_RETENTION_DAYS=7`、`ZO_COMPACT_PARQUET_COMPRESSION=zstd`、`ZO_TELEMETRY=false` |
| 凭据文件 | `infra/secrets/openobserve.env` | 仅含 `ZO_ROOT_USER_EMAIL`、`ZO_ROOT_USER_PASSWORD`，不入库；CI 冒烟前随机生成 |
| 日志轮转 | 11 个服务统一 `json-file`，`max-size=10m`、`max-file=3` | 单容器上限 30MB，11 容器合计不超过 330MB |
| 压缩归档 | 无 zip/tar 归档服务 | OpenObserve 内部使用 Parquet + zstd |

## 6. 查询与排障

- 时间路线：在 OpenObserve 选择 stream `wcow_logs`，按 `timestamp` 浏览。
- 业务路线：按 `traceid` 过滤后按 `step` 升序查看跨服务调用链，示例：

```sql
SELECT timestamp, level, service, message, traceid, step, error
FROM "wcow_logs"
WHERE traceid = 't-xxx'
ORDER BY step ASC, timestamp ASC
```

- 直连容器日志：`docker logs <container>` 查看原始 stdout JSON；Vector 异常时先检查 `docker logs wcow-vector-1`。
- OpenObserve 登录凭据读取 `infra/secrets/openobserve.env`；dev 环境需同时加载 `docker-compose.yml` 与 `docker-compose.dev.yml` 才暴露 5080 端口。

## 7. 变更与扩展流程

- 新增服务：更新 `contracts/common/log.schema.json` 的 service 枚举与 `contracts/common/examples/logs.json` 样例，同步 `infra/vector/vector.yaml` 的 `allowed` 白名单、`docs/logging-spec.md` 与 compose 标签。
- 新增字段：先改 schema 与样例，再更新各服务格式化器与 Vector fallback，最后执行 `wcow-tools check-contracts` 与各服务定向测试。
- 修改追踪规则：同步 `TraceConstant`、各服务追踪中间件、`platform-app` 下游透传逻辑与对应测试。
- 相关测试：契约测试 `tools/repo-tools/tests/test_contracts.py`、基础设施配置测试 `tools/repo-tools/tests/test_vector_config.py`，以及各服务日志/追踪测试文件。
