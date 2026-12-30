# platform-app 模块文档

> 对应代码目录：`services/platform-java/platform-app/`
> 最后核对日期：2026-12-30

## 1. 模块定位与职责边界

`platform-app` 是平台业务入口服务（Spring MVC），当前提供健康检查接口、链路追踪过滤、统一错误响应与统一 JSON 日志。

- 负责：`/api/v1/health` 健康检查；请求级 traceId/step 解析与响应头回写；异常到 `ErrorDto` 的统一映射；访问日志与 JSON 日志输出。
- 不负责：MCP 代理转发（在 `platform-gateway`）、业务编排（在 `orchestrator`）、认证与持久化（S1 阶段未实现）。
- 边界：仅依赖 `platform-common` 与 Spring MVC，不依赖 `platform-gateway`。

## 2. 目录结构

```text
platform-app/
├── build.gradle
├── Dockerfile
└── src/
    ├── main/
    │   ├── java/com/wcow/platform/app/
    │   │   ├── PlatformApplication.java          # 启动入口，解析日志级别并输出生效级别
    │   │   ├── health/HealthController.java      # GET /api/v1/health
    │   │   ├── health/HealthDto.java             # 健康检查响应记录（status、service）
    │   │   ├── logging/JsonLogLayout.java        # Log4j2 自定义 JSON 布局
    │   │   └── web/
    │   │       ├── TraceIdFilter.java            # 追踪过滤器：解析/生成上下文、回写响应头、访问日志
    │   │       └── GlobalExceptionHandler.java   # 全局异常处理，输出 ErrorDto
    │   └── resources/
    │       ├── application.yml                   # 端口、关闭 banner、仅暴露 health 端点
    │       └── log4j2-spring.xml                 # Root 级别引用 wcow.log.level，Console 使用 JsonLogLayout
    └── test/java/com/wcow/platform/app/
        ├── HealthControllerTest.java
        ├── TraceIdFilterTest.java
        ├── GlobalExceptionHandlerTest.java
        └── logging/JsonLogLayoutTest.java
```

## 3. 关键入口与处理流程

- 启动入口 `PlatformApplication.main`：读取 `WCOW_LOG_LEVEL` 原始值，调用 `LogLevelResolver.apply()` 写入系统属性 `wcow.log.level`；非法值先输出 WARN（提示回退 INFO），再输出 INFO 日志“日志级别已生效: `<级别>`”，最后执行 `SpringApplication.run`。
- 请求流程：`TraceIdFilter.doFilterInternal` 读取 `X-Trace-Id`（缺失或空白生成去连字符 32 位 UUID）与 `X-Trace-Step`（非法或小于 1 归一为 1），写入请求属性 `wcow.traceContext` 与 Log4j2 `ThreadContext`，回写同名响应头；调用链结束后按状态码记录访问日志（`request completed method=... path=... status=... durationMs=...`），`finally` 清理 `ThreadContext`。
- 异常流程：`GlobalExceptionHandler` 处理 `PlatformException`、`NoResourceFoundException`（404 `NOT_FOUND`）、`MethodArgumentNotValidException`（400 `INVALID_ARGUMENT`）与兜底 `Exception`（500 `INTERNAL` 并记录 ERROR 日志）；响应体 `ErrorDto.traceId` 优先取请求属性中的追踪上下文，缺失时兜底生成去连字符 UUID。
- 日志输出：`JsonLogLayout` 输出固定顺序字段 `timestamp`、`level`、`service`、可选 `traceId`+`step`、`logger`、`message`、可选 `error`；时间戳固定 `+08:00` 毫秒精度；`TRACE` 归一为 `DEBUG`、`FATAL` 归一为 `ERROR`。

## 4. 配置项与环境变量

| 名称 | 默认值 | 作用 | 来源文件 |
| --- | --- | --- | --- |
| `SERVER_PORT` | `8080` | 服务监听端口，Spring Boot 环境变量覆盖 `server.port` | `src/main/resources/application.yml` |
| `WCOW_LOG_LEVEL` | `INFO` | 日志级别阈值，非法值回退 `INFO` | `PlatformApplication`、`LogLevelResolver` |
| `WCOW_ENV` | `dev` | 运行环境标识，由 Compose 注入 | `infra/compose/docker-compose.yml` |
| `TZ` | `Asia/Shanghai` | 容器时区 | `infra/compose/docker-compose.yml` |
| `spring.main.banner-mode` | `off` | 关闭启动横幅，避免非 JSON 输出 | `src/main/resources/application.yml` |
| `management.endpoints.web.exposure.include` | `health` | 仅暴露健康检查端点 | `src/main/resources/application.yml` |

## 5. 依赖关系

- 运行时：`platform-common`、Spring Boot Web（Spring MVC）、Spring Boot Actuator、Log4j2（全局排除 Logback 与 `spring-boot-starter-logging`）。
- 测试：JUnit 5、Spring Boot Test。
- 允许依赖 `platform-common`；禁止依赖 `platform-gateway`。

## 6. 对外契约与接口

| 接口 | 方法 | 说明 |
| --- | --- | --- |
| `/api/v1/health` | GET | 返回 `{"status":"ok","service":"platform-app"}`，HTTP 200 |
| 其他路径 | 任意 | 未实现路径返回 404 与 `ErrorDto`（`NOT_FOUND`） |

- 错误响应结构对应 `contracts/common/error.schema.json`。
- 日志结构对应 `contracts/common/log.schema.json`，`service` 固定 `platform-app`。
- 请求/响应追踪头：`X-Trace-Id`、`X-Trace-Step`。

## 7. 日志与错误处理

- 日志框架：Log4j2，`log4j2-spring.xml` 的 Root 级别为 `${sys:wcow.log.level:-INFO}`，Console Appender 使用 `JsonLogLayout service="platform-app"`。
- 访问日志：5xx 记 ERROR、4xx 记 WARN、其余记 INFO，带当前请求 `traceId` 与 `step`；`/api/v1/health`、`/actuator/health` 状态码小于 400 时不输出访问日志。
- 未预期异常由 `GlobalExceptionHandler` 记录 ERROR（含 `error` 对象）并返回 500 `INTERNAL`。
- 业务异常通过 `PlatformException` 抛出，按 `ErrorCode` 映射状态码与 `retryable`。

## 8. 测试与门禁

- 测试文件：`HealthControllerTest`、`TraceIdFilterTest`、`GlobalExceptionHandlerTest`、`logging/JsonLogLayoutTest`。
- 定向测试命令：

```bash
cd services/platform-java && ./gradlew :platform-app:test --max-workers=1
cd services/platform-java && ./gradlew :platform-app:spotlessCheck --max-workers=1
```

## 9. 变更注意事项

- 启动入口在 `SpringApplication.run` 之前调用 `LogLevelResolver.apply()`，`log4j2-spring.xml` 只读取系统属性 `wcow.log.level`，不要在 XML 中直接读取未规范化的环境变量。
- `TraceIdFilter` 必须在 `finally` 清理 `ThreadContext`，避免线程复用导致追踪字段串号。
- 响应头 `X-Trace-Id`、`X-Trace-Step` 必须回写同值；错误响应 `ErrorDto.traceId` 必须与当前请求一致。
- 字符串去空白统一 `String#strip()`，字符串判空使用 `StringUtils`。
- 修改后执行 `spotlessCheck`。

## 10. 关联文档

- [AGENTS.md](../../AGENTS.md)
- [docs/project-structure-spec.md](../project-structure-spec.md)
- [docs/logging-spec.md](../logging-spec.md)
- [docs/api-development-spec.md](../api-development-spec.md)
- 契约：`contracts/common/error.schema.json`、`contracts/common/log.schema.json`、`contracts/http/openapi.yaml`
