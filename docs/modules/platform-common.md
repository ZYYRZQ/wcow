# platform-common 模块文档

> 对应代码目录：`services/platform-java/platform-common/`
> 最后核对日期：2026-12-30

## 1. 模块定位与职责边界

`platform-common` 是 Java 平台服务的公共模块，提供跨 `platform-app` 与 `platform-gateway` 共享的错误模型、链路追踪模型与日志级别解析工具。

- 负责：统一错误码枚举与错误载体、平台业务异常、追踪常量与追踪上下文记录、`WCOW_LOG_LEVEL` 解析。
- 不负责：HTTP 接口实现、日志格式化输出、网关转发逻辑、任何业务编排。
- 边界：仅依赖 JDK 与测试用 JUnit，不依赖 Spring 运行时，也不依赖 `platform-app` 或 `platform-gateway`。

## 2. 目录结构

```text
platform-common/
├── build.gradle
└── src/
    ├── main/java/com/wcow/platform/common/
    │   ├── error/
    │   │   ├── ErrorCode.java            # 统一错误码枚举（名称、HTTP 状态码、是否可重试）
    │   │   ├── ErrorDto.java             # 统一错误响应载体（code/message/traceId/retryable/details）
    │   │   └── PlatformException.java    # 平台业务异常，携带 ErrorCode 与可选 details
    │   ├── trace/
    │   │   ├── TraceConstant.java        # 追踪头名、属性键、ThreadContext 键、默认 step
    │   │   └── TraceContextDto.java      # 追踪上下文记录（traceId、step）
    │   └── logging/
    │       └── LogLevelResolver.java     # 读取 WCOW_LOG_LEVEL 解析级别并写入系统属性 wcow.log.level
    └── test/java/com/wcow/platform/common/
        └── trace/TraceContextDtoTest.java
```

## 3. 关键入口与处理流程

- `ErrorCode`：枚举名即对外错误码字符串，每项携带 HTTP 状态码与 `retryable` 标识；`getCode()` 返回枚举名，`getHttpStatus()` 返回状态码，`isRetryable()` 返回是否可重试。
- `ErrorDto`：`record ErrorDto(String code, String message, String traceId, boolean retryable, Map<String, Object> details)`，由各服务全局异常处理器填充并序列化为错误响应。
- `PlatformException`：`RuntimeException` 子类，构造时可带 `ErrorCode`、消息与可选 details，通过 `getCode()`、`getDetails()` 读取。
- `TraceConstant`：定义 `TRACE_ID_HEADER="X-Trace-Id"`、`TRACE_STEP_HEADER="X-Trace-Step"`、`TRACE_CONTEXT_ATTRIBUTE="wcow.traceContext"`、`TRACE_ID_CONTEXT_KEY="traceId"`、`TRACE_STEP_CONTEXT_KEY="step"`、`DEFAULT_STEP=1L`。
- `TraceContextDto`：`record TraceContextDto(String traceId, long step)`，step 最小为 1（由解析方保证归一）。
- `LogLevelResolver`：`resolve(String raw)` 大小写不敏感解析 `DEBUG/INFO/WARN/ERROR`，未设置、空白或非法值返回 `INFO`；`apply()` 读取环境变量 `WCOW_LOG_LEVEL`，解析后写入系统属性 `wcow.log.level` 并返回生效级别，供 `log4j2-spring.xml` 的 Root 级别引用。

## 4. 配置项与环境变量

| 名称 | 默认值 | 作用 | 来源文件 |
| --- | --- | --- | --- |
| `WCOW_LOG_LEVEL` | `INFO` | 解析后写入系统属性 `wcow.log.level`，决定 Java 服务 Root 日志级别 | `LogLevelResolver.ENV_KEY` |
| `wcow.log.level`（系统属性） | `INFO` | 启动入口写入、`log4j2-spring.xml` 读取的生效级别 | `LogLevelResolver.SYSTEM_PROPERTY` |

## 5. 依赖关系

- 运行时：仅 JDK 25，无第三方依赖。
- 测试：JUnit Jupiter（版本由 Spring Boot BOM 管理）。
- 允许被 `platform-app`、`platform-gateway` 依赖；禁止依赖 `platform-app`、`platform-gateway`（ArchUnit 校验）。

## 6. 对外契约与接口

- 错误模型对应 `contracts/common/error.schema.json`：`ErrorCode` 枚举名集合必须与契约 `code` 枚举一致（由 `platform-gateway` 的 `ErrorCodeContractTest` 校验）。
- 错误结构字段：`code`、`message`、`traceId`、`retryable`、`details`。
- 追踪头：`X-Trace-Id`、`X-Trace-Step`；traceId 为去除连字符的 32 位 UUID，step 为正整数。

## 7. 日志与错误处理

- 本模块不直接输出日志，仅提供常量、错误载体与级别解析。
- 异常由业务方抛出 `PlatformException`，由各服务全局异常处理器转换为 `ErrorDto` 并映射 HTTP 状态码。
- `LogLevelResolver` 不做日志输出，启动日志由 `PlatformApplication` 与 `GatewayApplication` 输出（非法值 WARN，生效级别 INFO）。

## 8. 测试与门禁

- 测试文件：`src/test/java/com/wcow/platform/common/trace/TraceContextDtoTest.java`，验证记录访问器与常量取值。
- 定向测试命令：

```bash
cd services/platform-java && ./gradlew :platform-common:test --max-workers=1
```

## 9. 变更注意事项

- 新增或修改 `ErrorCode` 时必须同步更新 `contracts/common/error.schema.json` 与示例 `contracts/common/examples/errors.json`，否则契约测试与 `wcow-tools check-contracts` 失败。
- Java 记录数据载体类名以 `Dto` 结尾；字符串去空白统一 `String#strip()`；禁止 `import static` 引入常量。
- 代码与注释禁止出现未定内容（`TODO`、`待确认`、`待补充`）。
- 修改后执行 `./gradlew spotlessCheck` 保持 Google Java 格式。

## 10. 关联文档

- [AGENTS.md](../../AGENTS.md)
- [docs/project-structure-spec.md](../project-structure-spec.md)
- [docs/logging-spec.md](../logging-spec.md)
- [docs/contract-spec.md](../contract-spec.md)
- 契约：`contracts/common/error.schema.json`、`contracts/common/log.schema.json`
