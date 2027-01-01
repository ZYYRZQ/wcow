# 项目结构与模块划分规范

## 1. 目录结构

```text
wcow/
├── AGENTS.md
├── pyproject.toml                         # uv workspace 根
├── pnpm-workspace.yaml                    # pnpm workspace 根
├── package.json                           # 根私有包 wcow
├── contracts/                             # 冻结契约
│   ├── common/error.schema.json
│   ├── common/error-message.schema.json
│   ├── common/log.schema.json
│   ├── common/examples/
│   ├── mcp/tool.schema.json
│   ├── mcp/tools/*.json
│   ├── events/event-envelope.schema.json
│   ├── events/payloads/*.schema.json
│   ├── events/asyncapi.yaml
│   └── http/openapi.yaml
├── docs/                                  # SDD 规范文档
│   ├── logging-spec.md                    # 日志框架设计规范
│   └── modules/                           # 10 个模块详细文档
├── db/                                    # 版本化数据库迁移脚本与统一说明
│   ├── README.md                          # 迁移说明、表结构、分区管理与索引重建命令
│   └── V1.0.0.sql                         # PG 初始化 SQL（扩展、9 张表、事件分区、索引、注释）
├── tools/repo-tools/                      # wcow-tools 契约/生成/卫生/冒烟/CI 监测工具
│   ├── src/wcow_tools/
│   └── tests/
├── services/
│   ├── platform-java/                     # Gradle 单项目（单一 JAR 与进程）
│   │   └── src/main/java/com/wcow/platform/  # 根包 PlatformApplication + common/config/feature/gateway/logging/web 子包
│   ├── mcp-code-go/
│   │   ├── cmd/mcp-code/main.go
│   │   └── internal/{contract,logging,server,tools}/
│   ├── mcp-intel-python/
│   ├── mcp-sandbox-rust/
│   │   ├── src/{main.rs,lib.rs,server.rs,logging.rs,stub.rs,contract/}
│   │   └── tests/
│   ├── orchestrator-python/
│   └── web/
│       ├── server-logger.mjs
│       ├── server-log-format.mjs
│       └── src/
├── infra/compose/                         # base/dev/test/prod compose 与 .env-*
├── infra/vector/vector.yaml               # Vector 采集与转发配置
├── infra/secrets/                         # 本地密钥目录（仅 .gitkeep 入库）
├── scripts/
│   ├── ci-local.sh                        # 本地模拟 CI（bash）
│   └── ci-local.ps1                       # 本地模拟 CI（PowerShell）
├── .githooks/pre-commit                   # 契约暂存时校验 Apifox 同步状态
├── .githooks/pre-push                     # 推送后台触发 ci-watch
└── .github/workflows/ci.yml
```

数据库迁移脚本统一存放在仓库根目录 `db/`，按 `V{主}.{次}.{修订}.sql` 版本化维护，不引入 Flyway；库表说明统一维护在 `db/README.md`，不再按版本拆分说明文档；当前脚本为 `V1.0.0.sql`，由 Compose 空库启动自动执行或已有实例手工执行。

## 2. 服务边界

| 服务 | 语言 | 端口 | 职责 |
| --- | --- | --- | --- |
| `platform-app` | Java | 8080 | 平台业务入口，健康检查、统一错误处理、`/api/mcp/{service}` 代理、错误归一化与 `/api/mcp/llm` 协议桩 |
| `orchestrator` | Python | 8000 | 任务编排，只暴露 `/health`，不直连 MCP |
| `mcp-code` | Go | 9101 | 代码检索 MCP 工具清单与 stub |
| `mcp-intel` | Python | 9102 | 代码理解 MCP 工具清单与 stub |
| `mcp-sandbox` | Rust | 9103 | 沙箱执行 MCP 工具清单与 stub |
| `web` | Next.js | 3000 | 前端事件流渲染 |

- 编排层不直连 MCP，必须经 `platform-app:8080/api/mcp/{service}`。
- MCP 三服务仅加入内部网络，不映射宿主机端口。
- 模型调用统一经 `platform-app:8080/api/mcp/llm` 的 `llm_chat`。

## 3. 模块与包命名

| 模块 | 根包 / 模块路径 |
| --- | --- |
| `platform-java` | 单一项目包结构：`com.wcow.platform`（`PlatformApplication`、`common`、`config`、`feature`、`gateway`、`logging`、`web`） |
| `mcp-code` | `wcow/mcp-code-go/internal/...`：`internal/logging`、`internal/server`、`internal/tools`、`internal/contract` |
| `mcp-intel` | `wcow_mcp_intel`：`app.py`、`middleware.py`、`stub.py`、`logging_setup.py`、`contract/`（`spec.py`、`tools_gen.py`） |
| `mcp-sandbox` | crate `wcow-mcp-sandbox`：`src/main.rs`、`src/lib.rs`、`src/logging.rs`、`src/stub.rs`、`src/server.rs`、`src/contract` |
| `orchestrator` | `wcow_orchestrator`：`app.py`、`logging_setup.py`、`__main__.py` |
| `repo-tools` | `wcow_tools` |
| `web` | `src/lib`、`src/components`、`src/app`；根目录 `server-logger.mjs`、`server-log-format.mjs`、`server-log-format.d.mts`，日志测试在 `src/lib/logging/` |

- `orchestrator` 轻量演进：源文件超过 20 个或出现两个及以上子域时，按 `wcow_orchestrator/<子域>/` 分包；MCP 客户端以 `Protocol` 接口与实现分离。
- `web` 轻量演进：源文件超过 20 个或出现两个及以上子域时，按 `src/features/<子域>/` 目录组织，目录内只导出公开组件。

## 4. 依赖方向

| 模块 | 允许依赖 | 禁止依赖 |
| --- | --- | --- |
| `platform-java` 的 `common..` | JDK、Spring、Spring Data Redis、Jackson（`tools.jackson`）、Log4j2 | `config..`、`feature..`、`gateway..`、`web..`、`logging..` |
| `platform-java` 的 `config..` | `common..`、MyBatis、Spring | `feature..`、`gateway..`、`web..` |
| `platform-java` 的 `feature/auth..` | `common..`、`config..`、`logging..`、`feature/user/api..`、`feature/email/api..`、`feature/audit/api..` | 其他 feature 非 api 包、`gateway..` |
| `platform-java` 的 `feature/user..` | `common..`、`config..`、`logging..`、`feature/email/api..`、`feature/audit/api..` | 其他 feature 非 api 包、`gateway..` |
| `platform-java` 的 `feature/email..` | `common..`、`config..`、`logging..` | 其他全部 feature 包、`gateway..` |
| `platform-java` 的 `feature/audit..` | `common..`、`config..`、`logging..` | 其他全部 feature 包、`gateway..` |
| `platform-java` 的 `feature/health..` | `common..`、`config..`、`logging..` | 其他全部 feature 包、`gateway..` |
| `platform-java` 的 `feature/team..` | `common..`、`config..`、`logging..`、`feature/project/api..`、`feature/user/api..` | 其他 feature 非 api 包、`gateway..` |
| `platform-java` 的 `feature/project..` | `common..`、`config..`、`logging..`、`feature/team/api..` | 其他 feature 非 api 包、`gateway..` |
| `platform-java` 的 `gateway..` | `common..`、`logging..`、Spring WebFlux | `feature..`、`config..` |
| `platform-java` 的 `logging..` 与 `web..` | `common..`、Spring、Log4j2 | `feature..`、`gateway..`、`config..` |
| `orchestrator` | FastAPI、uvicorn | 平台应用、MCP 服务 |
| `mcp-*` | 各自 SDK | 其他 MCP 服务、平台服务 |
| `web` | Next.js、React | 后端服务实现代码 |

```text
feature/auth ──> feature/user/api / feature/email/api / feature/audit/api ──> common
feature/user ──> feature/email/api / feature/audit/api ──> common
feature/team ──> feature/project/api / feature/user/api ──> common
feature/project ──> feature/team/api（仅 ProjectController 判权）
feature/email / feature/audit ──> common
config ──> common
gateway / web / logging ──> common
```

## 5. 测试目录

| 模块 | 测试目录 |
| --- | --- |
| `platform-java` | `src/test/java/com/wcow/platform/`：`common/trace/TraceContextDtoTest`、`common/util/{BcryptUtilTest,RespUtilTest,RedisUtilTest}`、`common/serialization/JsonSerializerTest`、`feature/health/HealthControllerTest`、`feature/auth/{AuthFlowIntegrationTest,JwtUtilTest,SessionServiceTest,AuthWebFilterTest,SessionControllerTest,PasswordResetServiceTest,PasswordResetControllerTest}`、`feature/user/{UserServiceTest,UserControllerTest,EmailCodeControllerTest}`、`feature/email/EmailCodeServiceTest`、`feature/audit/{AuditLogServiceTest,AuditPendingConsumerTest}`、`feature/team/{TeamServiceTest,InviteServiceTest,TeamControllerTest}`、`feature/project/{ProjectServiceTest,ProjectControllerTest}`、`logging/JsonLogLayoutTest`、`web/{TraceContextWebFilterTest,PlatformExceptionHandlerTest,IdempotencyWebFilterTest,NotImplementedStubControllerTest}`、`gateway/{McpProxyControllerTest,LlmToolControllerTest,McpProxyClientTest,McpErrorNormalizerTest}`、`architecture/{ArchitectureTest,ErrorCodeContractTest,ToolCatalogContractTest}`、`support/LogCapture` |
| `mcp-code-go` | 与源码同包的 `*_test.go`：`internal/logging/logging_test.go`、`internal/server/server_test.go`、`internal/server/trace_test.go`、`internal/contract/contract_test.go` |
| `mcp-intel-python` | `tests/`（`test_health.py`、`test_logging.py`、`test_tools.py`、`test_contract.py`） |
| `mcp-sandbox-rust` | `src/logging.rs` 内 `#[cfg(test)]`、`src/server.rs` 内 `#[cfg(test)]`、`tests/`（`contract_test.rs`、`health_test.rs`、`main_error_test.rs`） |
| `orchestrator-python` | `tests/`（`test_health.py`、`test_logging.py`） |
| `repo-tools` | `tests/`、`tests/fixtures/`（`test_cli.py`、`test_contracts.py`、`test_stub_gen.py`、`test_hygiene.py`、`test_vector_config.py`） |
| `web` | `src/lib/logging/server-log-format.test.ts`、`src/lib/mock/events.test.ts`、`src/components/EventStream.test.tsx` |

## 6. ArchUnit 规则清单

1. `com.wcow.platform.common..` 不依赖 `com.wcow.platform.feature..` 与 `com.wcow.platform.gateway..`。
2. `com.wcow.platform.config..` 不依赖 `com.wcow.platform.feature..` 与 `com.wcow.platform.gateway..`。
3. `com.wcow.platform.feature.auth..` 只允许依赖 `com.wcow.platform.feature.user.api..`、`com.wcow.platform.feature.email.api..`、`com.wcow.platform.feature.audit.api..`，不得依赖其他 feature 包。
4. `com.wcow.platform.feature.team..` 只允许依赖 `com.wcow.platform.feature.project.api..`、`com.wcow.platform.feature.user.api..`。
5. `com.wcow.platform.feature.project..` 只允许依赖 `com.wcow.platform.feature.team.api..`。
6. `com.wcow.platform.feature.user..` 只允许依赖 `com.wcow.platform.feature.email.api..`、`com.wcow.platform.feature.audit.api..`；`com.wcow.platform.feature.email..`、`com.wcow.platform.feature.audit..`、`com.wcow.platform.feature.health..` 不依赖任何其他 feature 包。
7. `com.wcow.platform.gateway..` 不依赖 `com.wcow.platform.feature..`、`com.wcow.platform.config..`；`web..`、`logging..` 不依赖 `feature..`、`gateway..`、`config..`。
8. `feature/*/api` 内接口均存在生产实现类。
9. `ErrorCode` 枚举名称集合等于 `contracts/common/error.schema.json` 的 `code` 枚举与 `contracts.py` `ERROR_CODES`。
10. `ToolCatalogGen.SERVICE_TOOLS` 与 `contracts/mcp/tools` 按 service 分组结果一致。
11. `feature..` 不调用 `reactor.core.publisher.Mono#fromCallable` 与 `reactor.core.publisher.Mono#fromRunnable`，阻塞调用统一经 `RespUtil` 包装。
12. 除 `com.wcow.platform.common.util.RedisUtil` 外全部生产包禁止依赖 `org.springframework.data.redis.core.StringRedisTemplate`、`RedisTemplate`、`RedisOperations`、`ReactiveRedisTemplate`、`ReactiveRedisOperations`。
13. `JsonMapper.builder()`、`new JsonMapper(`、`new ObjectMapper(` 调用仅允许出现在 `com.wcow.platform.common.serialization..` 与 `com.wcow.platform.feature.auth.JwtUtil`。

## 7. 编码约束

### 7.1 Java

- 记录数据载体类名以 `Dto` 结尾，禁止 `*View`、`*Result`、`*Command` 等后缀；异常载体 `ProxyResult` 为上游响应包装，不对外暴露。
- Redis 访问禁止业务代码直接调用 `StringRedisTemplate` 等 Redis 客户端，统一经 `common.util.RedisUtil`；后续 Redisson 分布式锁同样先封装进 common 层工具再使用，不直接注入 `RedissonClient`；新操作先扩展 `RedisUtil` 再使用。
- 全局 `ObjectMapper` Bean 由 `JsonSerializer.defaultMapper()` 构造；`JsonMapper.builder()`、`new JsonMapper(`、`new ObjectMapper(` 调用仅允许 `common.serialization` 与 `feature.auth.JwtUtil`（JWT 属协议格式，禁止 Long 转字符串）。
- 局部变量名禁止与为其赋值的方法同名。
- 字符串去空白统一 `String#strip()`，禁止 `String#trim()`；字符串判空用 `org.springframework.util.StringUtils`，集合判空用 `org.springframework.util.CollectionUtils`。
- 禁止 `import static` 引入常量；常量以 `XxxConstant.NAME` 引用。
- 接口与类不得保留无引用接口；单一实现且无跨模块调用不建接口。
- 代码与注释禁止出现未定内容（`待确认`、`待补充`、`TODO`）。
- SQL 编写：条件构造统一 `LambdaQueryWrapper`、`LambdaUpdateWrapper` 或 `Wrappers.lambdaQuery()`、`Wrappers.lambdaUpdate()`，列名使用方法引用 `Entity::getXxx`，禁止 `QueryWrapper`、`UpdateWrapper` 与字符串列名重载。
- SQL 编写：禁止 `inSql`、`notInSql`、`apply`、`last`、`exists`、`notExists`、`having` 字符串 SQL 片段方法，禁止在 Service 拼接 SQL 字符串。
- SQL 编写：子查询改为先以 Lambda 条件查询 id 集合，再以 `in(SFunction, Collection)` 查询，集合为空直接返回空结果不执行查询。
- SQL 编写：排序统一 `orderBy(boolean condition, boolean isAsc, SFunction column)`，禁止字符串列名排序。
- SQL 编写：Mapper 自定义 SQL 仅允许 `#{...}` 参数绑定，禁止 `${...}` 与字符串拼接，多表、聚合、子查询写入 Mapper 注解或 XML。
- SQL 编写：以上约束由 `ArchitectureTest#sqlWrappersUseLambdaAndNoStringSql` 门禁校验，命中即测试失败。

### 7.2 其他语言

- Go：使用 `gofmt` 与 `golangci-lint` 默认规则，错误结构字段名固定 `code`、`message`、`traceId`、`retryable`。
- Python：使用 `ruff` 与 `mypy` 严格检查，类型注解完整，公开函数带返回类型。
- Rust：使用 2024 edition，`cargo fmt` 与 `clippy -D warnings` 零告警。
- TypeScript：严格模式，禁止 `any`，组件导出命名与文件名一致。

### 7.3 生成文件

- 生成文件（`tools_gen.go`、`tools_gen.py`、`tools_gen.rs`、`ToolCatalogGen.java`）禁止手工修改，统一由 `wcow-tools generate-stubs` 产出。
