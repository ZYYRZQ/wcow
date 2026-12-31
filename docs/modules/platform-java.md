# platform-java 模块文档

> 对应代码目录：`services/platform-java/`
> 最后核对日期：2026-12-31

## 1. 模块定位与职责边界

`platform-java` 是合并后的单一 Gradle 项目、单一 Spring Boot 服务、单一 JAR、单一进程与单一端口 8080，服务名保留 `platform-app`，统一使用 Spring WebFlux（响应式栈，移除 Spring MVC）。

- 负责：`/api/v1/health` 健康检查、请求级 traceId/step 解析与响应头回写、异常到 `ErrorDto` 的统一映射、统一 JSON 日志输出、`/mcp/{service}` 代理转发与 SSE 载荷提取、MCP 协议版本校验（`2025-11-25`）、上游错误归一化、`/mcp/llm` 协议桩。
- 不负责：业务编排（在 `orchestrator`）、MCP 工具真实实现（三服务当前为 stub）、模型真实调用（`llm_chat` 返回 `NOT_IMPLEMENTED`）、认证与持久化（S1 阶段未实现）。
- 边界：源码树保留 `com.wcow.platform.common`、`com.wcow.platform.app`、`com.wcow.platform.gateway` 包边界，新增根包启动类与 `logging`、`web` 包；`common..` 不依赖 `app..` 与 `gateway..`，`app..` 不依赖 `gateway..`，`gateway..` 不依赖 `app..`，`web..` 与 `logging..` 只依赖 `common..`、Spring 与 Log4j2。

## 2. 目录结构

```text
platform-java/
├── build.gradle                                   # 单项目构建脚本：WebFlux、Log4j2、Spotless、bootJar 固定 platform-app.jar
├── settings.gradle                                # 根项目 wcow-platform，无子模块 include
├── gradle.properties                              # org.gradle.warning.mode=fail
├── Dockerfile                                     # 多阶段构建：gradle:9-jdk25 构建，eclipse-temurin:25-jre 运行，EXPOSE 8080
├── gradlew / gradlew.bat / gradle/wrapper/
└── src/
    ├── main/
    │   ├── java/com/wcow/platform/
    │   │   ├── PlatformApplication.java           # 根包启动入口，解析日志级别并启动应用
    │   │   ├── common/
    │   │   │   ├── error/{ErrorCode.java,ErrorDto.java,PlatformException.java}
    │   │   │   ├── logging/LogLevelResolver.java
    │   │   │   └── trace/{TraceConstant.java,TraceContextDto.java}
    │   │   ├── app/health/{HealthController.java,HealthDto.java}
    │   │   ├── gateway/
    │   │   │   ├── config/{GatewayConfig.java,UpstreamProperties.java}
    │   │   │   ├── contract/ToolCatalogGen.java   # 由 wcow-tools generate-stubs 生成，禁止手工修改
    │   │   │   ├── error/McpErrorNormalizer.java
    │   │   │   ├── llm/LlmToolController.java
    │   │   │   └── proxy/{McpProtocolConstant.java,McpProxyClient.java,McpProxyController.java,ProxyResult.java}
    │   │   ├── logging/{JsonLogLayout.java,TraceContextLog.java}
    │   │   └── web/{TraceContextWebFilter.java,PlatformExceptionHandler.java}
    │   └── resources/
    │       ├── application.yml                    # 端口 8080、关闭 banner、上游地址、仅暴露 health
    │       └── log4j2-spring.xml                  # Root 级别引用 wcow.log.level，Console 使用 JsonLogLayout
    └── test/java/com/wcow/platform/
        ├── architecture/{ArchitectureTest.java,ErrorCodeContractTest.java,ToolCatalogContractTest.java}
        ├── common/trace/TraceContextDtoTest.java
        ├── app/HealthControllerTest.java
        ├── logging/JsonLogLayoutTest.java
        ├── web/{TraceContextWebFilterTest.java,PlatformExceptionHandlerTest.java}
        ├── gateway/{McpProxyControllerTest.java,LlmToolControllerTest.java,McpProxyClientTest.java,McpErrorNormalizerTest.java}
        └── support/LogCapture.java                # 测试用日志捕获器，service 固定 platform-app
```

## 3. 关键入口与处理流程

- 启动入口 `PlatformApplication.main`：读取 `WCOW_LOG_LEVEL` 原始值，调用 `LogLevelResolver.apply()` 写入系统属性 `wcow.log.level`；非法值先输出 WARN（提示回退 INFO），再输出 INFO 日志“日志级别已生效: `<级别>`”，最后执行 `SpringApplication.run`。
- 请求流程：`TraceContextWebFilter`（`@Order(Ordered.HIGHEST_PRECEDENCE)`）读取 `X-Trace-Id`（缺失或空白生成去连字符 32 位 UUID）与 `X-Trace-Step`（缺失、非法或小于 1 归一为 1），写入 exchange 属性 `wcow.traceContext` 与响应头；`doFinally` 按状态码记录访问日志（`request completed method=... path=... status=... durationMs=...`）；`/api/v1/health` 与 `/actuator/health` 状态码小于 400 时不输出访问日志。
- 异常流程：`PlatformExceptionHandler` 处理 `PlatformException`（按 `ErrorCode` 映射状态码与 `retryable`，5xx 记录 ERROR、4xx 不额外记录）、`ResponseStatusException`（404 归一 `NOT_FOUND`，其余状态原样返回空响应体）、`WebExchangeBindException`（400 `INVALID_ARGUMENT`）与兜底 `Exception`（500 `INTERNAL` 并记录 ERROR）；`ErrorDto.traceId` 优先取 exchange 属性中的追踪上下文，缺失时兜底生成去连字符 UUID 并写回属性。
- 代理流程：`McpProxyController.proxy` 校验服务名是否在 `wcow.gateway.upstreams` 中（否则 `NOT_FOUND`），校验协议版本（`initialize` 校验请求体 `params.protocolVersion`，其余校验 `MCP-Protocol-Version` 请求头，不匹配返回 400 `INVALID_ARGUMENT`），再调用 `McpProxyClient.forward` 转发；`McpProxyClient` 透传 `Mcp-Session-Id`、`Accept`、协议版本，并将下游 `X-Trace-Step` 设为当前 step + 1。
- 响应处理：上游状态码 `>=400` 映射为 `UPSTREAM_ERROR`；`text/event-stream` 响应提取首个合法 JSON 的 `data:` 行后归一化；普通 JSON 响应经 `McpErrorNormalizer.normalizeToolResult` 与 `normalizeJsonRpcError` 归一化后返回；转发异常经 `onErrorResume` 转为 `ErrorDto` 并记录 ERROR 日志。
- LLM 桩流程：`LlmToolController.handle` 解析 JSON-RPC，`initialize` 返回协议版本与 `serverInfo`，`notifications/initialized` 返回 202，`tools/list` 返回 `ToolCatalogGen.LLM_CHAT_DESCRIPTOR_JSON` 描述符，`tools/call` 返回 `isError=true` 的 `NOT_IMPLEMENTED` 错误，未知方法返回 JSON-RPC `-32601`。
- 日志输出：`JsonLogLayout` 输出固定顺序字段 `timestamp`、`level`、`service`、可选 `traceId`+`step`、`logger`、`message`、可选 `error`；时间戳固定 `+08:00` 毫秒精度；`TRACE` 归一为 `DEBUG`、`FATAL` 归一为 `ERROR`。

## 4. 配置项与环境变量

| 名称 | 默认值 | 作用 | 来源文件 |
| --- | --- | --- | --- |
| `SERVER_PORT` | `8080` | 服务监听端口，Spring Boot 环境变量覆盖 `server.port` | `src/main/resources/application.yml` |
| `wcow.gateway.upstreams.mcp-code` | `http://mcp-code:9101/mcp` | 上游 mcp-code MCP 端点 | `application.yml` / `UpstreamProperties` |
| `wcow.gateway.upstreams.mcp-intel` | `http://mcp-intel:9102/mcp` | 上游 mcp-intel MCP 端点 | 同上 |
| `wcow.gateway.upstreams.mcp-sandbox` | `http://mcp-sandbox:9103/mcp` | 上游 mcp-sandbox MCP 端点 | 同上 |
| `WCOW_LOG_LEVEL` | `INFO` | 日志级别阈值，非法值回退 `INFO` | `PlatformApplication`、`LogLevelResolver` |
| `WCOW_ENV` | `dev` | 运行环境标识 | `infra/compose/docker-compose.yml` |
| `TZ` | `Asia/Shanghai` | 容器时区 | `infra/compose/docker-compose.yml` |
| `spring.main.banner-mode` | `off` | 关闭启动横幅，避免非 JSON 输出 | `src/main/resources/application.yml` |
| `management.endpoints.web.exposure.include` | `health` | 仅暴露健康检查端点 | `src/main/resources/application.yml` |
| `MCP-Protocol-Version`（请求头） | 无 | 非 `initialize` 请求必须等于 `2025-11-25` | `McpProtocolConstant` |
| `Mcp-Session-Id`（请求/响应头） | 无 | MCP 会话标识透传 | `McpProxyController`、`McpProxyClient` |

## 5. 依赖关系

- 运行时：Spring Boot WebFlux、Spring Boot Validation、Spring Boot Actuator、Reactor Netty、Log4j2（全局排除 Logback 与 `spring-boot-starter-logging`，排除 Netty 原生库以使用 JDK NIO）。
- 测试：JUnit 5、Spring Boot Test、Reactor Test、ArchUnit 1.5.1。
- 包级依赖方向：`common..` 不依赖 `app..` 与 `gateway..`；`app..` 不依赖 `gateway..`；`gateway..` 不依赖 `app..`；`web..` 与 `logging..` 只依赖 `common..`、Spring 与 Log4j2。
- 合并后不再存在 `platform-common`、`platform-app`、`platform-gateway` 三个 Gradle 子项目及其互相依赖。

## 6. 对外契约与接口

| 接口 | 方法 | 说明 |
| --- | --- | --- |
| `/api/v1/health` | GET | 返回 `{"status":"ok","service":"platform-app"}`，HTTP 200 |
| `/actuator/health` | GET | Actuator 健康检查端点 |
| `/mcp/{service}` | POST | 代理到 `wcow.gateway.upstreams` 配置的上游服务，`service` 为 `mcp-code`/`mcp-intel`/`mcp-sandbox` |
| `/mcp/llm` | POST | LLM 工具 MCP 协议桩：`initialize`、`notifications/initialized`、`tools/list`、`tools/call` |
| 其他路径 | 任意 | 未实现路径返回 404 与 `ErrorDto`（`NOT_FOUND`） |

- 统一协议版本：`2025-11-25`（`McpProtocolConstant.VERSION`），不匹配返回 400 `INVALID_ARGUMENT`。
- 错误结构对应 `contracts/common/error.schema.json`；日志结构对应 `contracts/common/log.schema.json`，`service` 固定 `platform-app`。
- 请求/响应追踪头：`X-Trace-Id`、`X-Trace-Step`。
- `ToolCatalogGen.SERVICE_TOOLS` 与 `LLM_CHAT_DESCRIPTOR_JSON` 为生成内容，禁止手工修改。

## 7. 日志与错误处理

- 日志框架：Log4j2，`log4j2-spring.xml` 的 Root 级别为 `${sys:wcow.log.level:-INFO}`，Console 使用 `JsonLogLayout service="platform-app"`；插件注册由 `log4j-core` annotationProcessor 生成，不使用 `packages` 扫描。
- 追踪上下文在 Reactor 回调中由 `TraceContextLog` 显式写入/清理 `ThreadContext`，避免线程切换丢字段。
- 访问日志由 `TraceContextWebFilter` 记录：5xx 记 ERROR、4xx 记 WARN、其余记 INFO，带当前请求 `traceId` 与 `step`；`/api/v1/health`、`/actuator/health` 状态码小于 400 时不输出访问日志。
- 业务异常通过 `PlatformException` 抛出，由 `PlatformExceptionHandler` 按 `ErrorCode` 映射状态码与 `retryable`；4xx 不额外记录 ERROR，5xx 与未预期异常记录带 `traceId`、`step`、`error` 的 ERROR 日志。
- 错误归一化规则：`PlatformException` 保留原错误码；超时类异常（`ReadTimeoutException`、`TimeoutException`、类名含 `Timeout`）映射为可重试 `TIMEOUT`；其余映射为 `UPSTREAM_ERROR`；JSON-RPC 错误码 `-32700/-32600/-32602`→`INVALID_ARGUMENT`、`-32601`→`NOT_FOUND`、`-32603`→`INTERNAL`、其余→`UPSTREAM_ERROR`；全部归一化方法接收调用方 traceId，禁止内部随机生成。

## 8. 测试与门禁

- 测试文件：`architecture/ArchitectureTest`、`architecture/ErrorCodeContractTest`、`architecture/ToolCatalogContractTest`、`common/trace/TraceContextDtoTest`、`app/HealthControllerTest`、`logging/JsonLogLayoutTest`、`web/TraceContextWebFilterTest`、`web/PlatformExceptionHandlerTest`、`gateway/McpProxyControllerTest`、`gateway/McpProxyClientTest`、`gateway/LlmToolControllerTest`、`gateway/McpErrorNormalizerTest`（辅助类 `support/LogCapture`）。
- 定向测试命令：

```bash
cd services/platform-java && ./gradlew spotlessCheck test --max-workers=1
cd services/platform-java && ./gradlew bootJar --max-workers=1
```

## 9. 变更注意事项

- 启动入口在 `SpringApplication.run` 之前调用 `LogLevelResolver.apply()`，`log4j2-spring.xml` 只读取系统属性 `wcow.log.level`，不要在 XML 中直接读取未规范化的环境变量。
- 修改 `contracts/mcp/tools/*.json` 后必须执行 `uv run --package wcow-repo-tools wcow-tools generate-stubs` 重新生成 `ToolCatalogGen.java`，并运行 `generate-stubs --check` 校验一致性。
- `ObjectMapper` 统一使用 `GatewayConfig` 提供的唯一 Bean，生产代码禁止 `new ObjectMapper()`。
- `ProxyResult` 仅内部使用，不对外暴露；上游服务名白名单来自配置键，禁止拼接任意 URL。
- `TraceContextLog` 每次输出前后必须 put/clear `ThreadContext`；响应头 `X-Trace-Id`、`X-Trace-Step` 必须回写同值，错误响应 `ErrorDto.traceId` 必须与当前请求一致。
- Java 记录类名以 `Dto` 结尾，字符串去空白使用 `String#strip()`，字符串判空使用 `StringUtils`，禁止 `import static` 引入常量。
- 保持单一 `bootJar` 输出 `build/libs/platform-app.jar`；禁止引入 Spring MVC 依赖导致 Boot 退回 Servlet 栈。
- 修改后执行 `spotlessCheck`。

## 10. 关联文档

- [AGENTS.md](../../AGENTS.md)
- [docs/project-structure-spec.md](../project-structure-spec.md)
- [docs/logging-spec.md](../logging-spec.md)
- [docs/contract-spec.md](../contract-spec.md)
- [docs/api-development-spec.md](../api-development-spec.md)
- 契约：`contracts/common/error.schema.json`、`contracts/common/log.schema.json`、`contracts/mcp/tool.schema.json`、`contracts/mcp/tools/*.json`、`contracts/http/openapi.yaml`
