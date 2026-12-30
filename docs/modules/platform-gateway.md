# platform-gateway 模块文档

> 对应代码目录：`services/platform-java/platform-gateway/`
> 最后核对日期：2026-12-30

## 1. 模块定位与职责边界

`platform-gateway` 是平台中心化网关（Spring WebFlux），负责将 `/mcp/{service}` 请求转发到上游 MCP 服务、校验 MCP 协议版本、归一化上游错误，并在 `/mcp/llm` 提供 LLM 工具协议桩。

- 负责：MCP 代理转发与 SSE 载荷提取、协议版本校验（统一版本 `2025-11-25`）、错误归一化为 `ErrorDto`、`/mcp/llm` 的 `initialize`/`tools/list`/`tools/call` 桩、追踪上下文透传（下游 step + 1）。
- 不负责：业务接口实现、模型真实调用（`llm_chat` 当前返回 `NOT_IMPLEMENTED`）、认证与审计（S1 阶段未实现）。
- 边界：仅依赖 `platform-common` 与 Spring WebFlux，不依赖 `platform-app`。

## 2. 目录结构

```text
platform-gateway/
├── build.gradle
├── Dockerfile
└── src/
    ├── main/
    │   ├── java/com/wcow/platform/gateway/
    │   │   ├── GatewayApplication.java             # 启动入口，解析日志级别并输出生效级别
    │   │   ├── config/GatewayConfig.java           # 全局唯一 ObjectMapper Bean、30s 超时 WebClient
    │   │   ├── config/UpstreamProperties.java      # wcow.gateway.upstreams.* 绑定
    │   │   ├── proxy/McpProxyController.java       # POST /mcp/{service}
    │   │   ├── proxy/McpProxyClient.java           # 上游转发与追踪头透传
    │   │   ├── proxy/McpProtocolConstant.java      # 协议版本 2025-11-25 与请求头名
    │   │   ├── proxy/ProxyResult.java              # 上游响应内部包装载体，不对外暴露
    │   │   ├── llm/LlmToolController.java          # POST /mcp/llm 协议桩
    │   │   ├── error/McpErrorNormalizer.java       # 工具错误/JSON-RPC 错误/异常归一化
    │   │   ├── logging/JsonLogLayout.java          # 网关 JSON 日志布局
    │   │   ├── logging/TraceContextLog.java        # Reactor 回调中显式 put/clear ThreadContext
    │   │   ├── web/TraceContextWebFilter.java      # 最高优先级追踪过滤器与访问日志
    │   │   ├── web/GatewayExceptionHandler.java    # 全局异常处理，回填 traceId
    │   │   └── contract/ToolCatalogGen.java        # 由 wcow-tools generate-stubs 生成，禁止手工修改
    │   └── resources/
    │       ├── application.yml                     # 端口 8081、上游地址、仅暴露 health
    │       └── log4j2-spring.xml                   # Root 级别引用 wcow.log.level
    └── test/java/com/wcow/platform/
        ├── architecture/ArchitectureTest.java      # 模块依赖方向
        ├── architecture/ErrorCodeContractTest.java # ErrorCode 与契约枚举一致
        ├── architecture/ToolCatalogContractTest.java # 工具目录与契约一致
        └── gateway/                                # 控制器、客户端、错误归一化、过滤器、日志布局测试
```

## 3. 关键入口与处理流程

- 启动入口 `GatewayApplication.main`：与 `platform-app` 相同，先解析 `WCOW_LOG_LEVEL` 写入 `wcow.log.level`，输出非法 WARN 与生效级别 INFO，再执行 `SpringApplication.run`。
- 代理流程：`TraceContextWebFilter` 在最高优先级解析/生成追踪上下文、写 exchange 属性与响应头，`doFinally` 记录访问日志；`McpProxyController.proxy` 校验服务名是否在 `wcow.gateway.upstreams` 中（否则 `NOT_FOUND`），校验协议版本（`initialize` 校验请求体 `params.protocolVersion`，其余校验 `MCP-Protocol-Version` 请求头，不匹配返回 400 `INVALID_ARGUMENT`），再调用 `McpProxyClient.forward` 转发；`McpProxyClient` 透传 `Mcp-Session-Id`、`Accept`、协议版本，并将下游 `X-Trace-Step` 设为当前 step + 1。
- 响应处理：上游状态码 `>=400` 映射为 `UPSTREAM_ERROR`；`text/event-stream` 响应提取首个合法 JSON 的 `data:` 行后归一化；普通 JSON 响应经 `McpErrorNormalizer.normalizeToolResult` 与 `normalizeJsonRpcError` 归一化后返回；转发异常经 `onErrorResume` 转为 `ErrorDto` 并记录 ERROR 日志。
- LLM 桩流程：`LlmToolController.handle` 解析 JSON-RPC，`initialize` 返回协议版本与 `serverInfo`，`notifications/initialized` 返回 202，`tools/list` 返回 `ToolCatalogGen.LLM_CHAT_DESCRIPTOR_JSON` 描述符，`tools/call` 返回 `isError=true` 的 `NOT_IMPLEMENTED` 错误，未知方法返回 JSON-RPC `-32601`。

## 4. 配置项与环境变量

| 名称 | 默认值 | 作用 | 来源文件 |
| --- | --- | --- | --- |
| `SERVER_PORT` | `8081` | 服务监听端口 | `src/main/resources/application.yml` |
| `wcow.gateway.upstreams.mcp-code` | `http://mcp-code:9101/mcp` | 上游 mcp-code MCP 端点 | `application.yml` / `UpstreamProperties` |
| `wcow.gateway.upstreams.mcp-intel` | `http://mcp-intel:9102/mcp` | 上游 mcp-intel MCP 端点 | 同上 |
| `wcow.gateway.upstreams.mcp-sandbox` | `http://mcp-sandbox:9103/mcp` | 上游 mcp-sandbox MCP 端点 | 同上 |
| `WCOW_LOG_LEVEL` | `INFO` | 日志级别阈值，非法值回退 `INFO` | `GatewayApplication`、`LogLevelResolver` |
| `WCOW_ENV` | `dev` | 运行环境标识 | `infra/compose/docker-compose.yml` |
| `TZ` | `Asia/Shanghai` | 容器时区 | `infra/compose/docker-compose.yml` |
| `MCP-Protocol-Version`（请求头） | 无 | 非 `initialize` 请求必须等于 `2025-11-25` | `McpProtocolConstant` |
| `Mcp-Session-Id`（请求/响应头） | 无 | MCP 会话标识透传 | `McpProxyController`、`McpProxyClient` |

## 5. 依赖关系

- 运行时：`platform-common`、Spring WebFlux、Reactor Netty、Log4j2（全局排除 Logback）。
- 测试：JUnit 5、ArchUnit、Spring Boot Test。
- 允许依赖 `platform-common`；禁止依赖 `platform-app`（测试依赖 `platform-app` 仅用于 ArchUnit 扫描）。

## 6. 对外契约与接口

| 接口 | 方法 | 说明 |
| --- | --- | --- |
| `/mcp/{service}` | POST | 代理到 `wcow.gateway.upstreams` 配置的上游服务，`service` 为 `mcp-code`/`mcp-intel`/`mcp-sandbox` |
| `/mcp/llm` | POST | LLM 工具 MCP 协议桩：`initialize`、`notifications/initialized`、`tools/list`、`tools/call` |
| `/actuator/health` | GET | 健康检查（Compose healthcheck 使用） |

- 统一协议版本：`2025-11-25`（`McpProtocolConstant.VERSION`），不匹配返回 400 `INVALID_ARGUMENT`。
- 错误结构对应 `contracts/common/error.schema.json`；工具目录对应 `contracts/mcp/tools/*.json`。
- `ToolCatalogGen.SERVICE_TOOLS` 与 `LLM_CHAT_DESCRIPTOR_JSON` 为生成内容，禁止手工修改。

## 7. 日志与错误处理

- 日志框架：Log4j2，`log4j2-spring.xml` 的 Root 级别为 `${sys:wcow.log.level:-INFO}`，Console 使用 `JsonLogLayout service="platform-gateway"`。
- 追踪上下文在 Reactor 回调中由 `TraceContextLog` 显式写入/清理 `ThreadContext`，避免线程切换丢字段。
- 访问日志由 `TraceContextWebFilter` 记录，格式与级别映射同 `platform-app`；`/actuator/health` 状态码小于 400 时不输出访问日志。
- 错误归一化规则：`PlatformException` 保留原错误码；超时类异常（`ReadTimeoutException`、`TimeoutException`、类名含 `Timeout`）映射为可重试 `TIMEOUT`；其余映射为 `UPSTREAM_ERROR`；JSON-RPC 错误码 `-32700/-32600/-32602`→`INVALID_ARGUMENT`、`-32601`→`NOT_FOUND`、`-32603`→`INTERNAL`、其余→`UPSTREAM_ERROR`。
- 全部归一化方法接收调用方 traceId，禁止内部随机生成。

## 8. 测试与门禁

- 测试文件：`architecture/ArchitectureTest`、`architecture/ErrorCodeContractTest`、`architecture/ToolCatalogContractTest`、`gateway/McpProxyControllerTest`、`gateway/McpProxyClientTest`、`gateway/LlmToolControllerTest`、`gateway/McpErrorNormalizerTest`、`gateway/TraceContextWebFilterTest`、`gateway/GatewayExceptionHandlerTest`、`gateway/logging/JsonLogLayoutTest`（辅助类 `LogCapture`）。
- 定向测试命令：

```bash
cd services/platform-java && ./gradlew :platform-gateway:test --max-workers=1
cd services/platform-java && ./gradlew :platform-gateway:spotlessCheck --max-workers=1
```

## 9. 变更注意事项

- 修改 `contracts/mcp/tools/*.json` 后必须执行 `uv run --package wcow-repo-tools wcow-tools generate-stubs` 重新生成 `ToolCatalogGen.java`，并运行 `generate-stubs --check` 校验一致性。
- `ObjectMapper` 统一使用 `GatewayConfig` 提供的唯一 Bean，生产代码禁止 `new ObjectMapper()`。
- `ProxyResult` 仅网关内部使用，不对外暴露。
- 上游服务名白名单来自配置键，禁止拼接任意 URL。
- Java 记录类名以 `Dto` 结尾，字符串去空白使用 `String#strip()`。

## 10. 关联文档

- [AGENTS.md](../../AGENTS.md)
- [docs/project-structure-spec.md](../project-structure-spec.md)
- [docs/logging-spec.md](../logging-spec.md)
- [docs/contract-spec.md](../contract-spec.md)
- 契约：`contracts/common/error.schema.json`、`contracts/mcp/tool.schema.json`、`contracts/mcp/tools/*.json`
