# AGENTS.md — wcow 开发规范

## 1. 技术栈与版本基线

| 领域 | 基线 |
| --- | --- |
| Java 平台 | Java 25 LTS + Spring Boot 4.0.x + Gradle 9.x（Wrapper）+ Spotless |
| 编排 / 算法 MCP | Python 3.13 + uv + FastAPI + FastMCP 2.x |
| 代码检索 MCP | Go 1.25 + 官方 MCP Go SDK |
| 沙箱 MCP | Rust 2024 edition + rmcp + tokio |
| Web | Next.js 16（App Router）+ React 19 + TypeScript + pnpm 10 + Node 24 LTS |
| 中间件 | pgvector/pgvector:pg18、redis:8-alpine、rabbitmq:4-management |
| 日志 | 统一 JSON 日志契约、Java Log4j2、Vector 0.64.0、OpenObserve v1.3.0 |
| MCP 协议 | 统一版本 `2025-11-25`，入口校验 `MCP-Protocol-Version` |
| 测试 | JUnit 5 + ArchUnit、pytest、go test、cargo test、Vitest + Testing Library + ajv |

## 2. 文档定位与索引

- `AGENTS.md` 是总入口与目录索引：只写跨任务通用的硬性规则，不承载某一类任务的详细流程。
- 某一类任务需要详细规则时写入 `docs/` 对应文档并在本节登记；新增规则先判断归属，通用写 `AGENTS.md`，专项写 `docs/`。
- 每次修改任一文档后，必须检查 `AGENTS.md` 与 `docs/` 其他文档是否需要同步更新。

| 任务类型 | 详细文档 |
| --- | --- |
| 目录结构、服务边界、模块命名、依赖方向、ArchUnit 规则 | [docs/project-structure-spec.md](docs/project-structure-spec.md) |
| 契约目录、错误码、事件、stub 生成与 `--check` | [docs/contract-spec.md](docs/contract-spec.md) |
| 方案编写（七节结构、格式、测试边界与用例、TDD） | [docs/plan-development-spec.md](docs/plan-development-spec.md) |
| 需求确认与改动边界（需求映射、改动分级、提问规则） | [docs/change-scope-spec.md](docs/change-scope-spec.md) |
| 测试卫生规则 A1/A2/A3/HY1 与门禁 | [docs/test-maintenance-spec.md](docs/test-maintenance-spec.md) |
| 真实环境接口验收与记录格式 | [docs/acceptance-spec.md](docs/acceptance-spec.md) |
| HTTP 接口设计（RESTful、状态码、分页、错误、OpenAPI） | [docs/api-development-spec.md](docs/api-development-spec.md) |
| 环境职责、Compose、env 变量、日志级别使用规则、CI 任务与镜像推送 | [docs/engineering-spec.md](docs/engineering-spec.md) |
| 日志框架总体架构、契约字段、追踪传播、各服务实现结构、Vector/OpenObserve 配置与查询 | [docs/logging-spec.md](docs/logging-spec.md) |
| 模块文档、关键代码注释、变更前文档影响评估与文档代码一致性 | [docs/documentation-spec.md](docs/documentation-spec.md) |

## 3. 依赖引入规则

- 依赖、基础镜像与 CI 运行环境一律使用固定版本号，禁止 latest、stable 等浮动标签；禁止 SNAPSHOT、Alpha、Beta、RC、Milestone 等预发布版本。
- 固定版本选择当前项目技术栈兼容的最新稳定版本，优先级：兼容 > 最新 > 稳定。
- 引入依赖或包按需、最小化：先确认现有依赖与标准库无法实现，不为单一小功能引入整套库。
- 依赖只开启实际用到的能力（如 Cargo features、starter 粒度），禁止全量特性。
- 仅开发或测试期使用的依赖放入开发依赖组（Python `[dependency-groups].dev`、Web `devDependencies`、Gradle `testImplementation`），不得进入运行时依赖。
- 已无引用的依赖必须移除；新增依赖前核对传递依赖，排除未使用、重复或冲突的传递依赖。
- Java 侧版本由根 `build.gradle` 的 Spring Boot 插件与 dependency-management 统一管理，模块脚本不写版本号。

## 4. 配置与运行

- 所有 Gradle 命令经 `services/platform-java/gradlew` 执行并附加 `--max-workers=1`。
- Python 统一经根目录 `uv run --package <包名>` 执行；Web 统一经 `pnpm --filter wcow-web` 执行。
- Go 与 Rust 在各自服务目录执行。
- 日志一律输出 stdout，容器内不写日志文件。
- 服务地址与端口由环境变量覆盖，默认值见各服务 `application.yml` 或 `main` 入口。

常用命令：

```bash
uv sync
uv run --package wcow-repo-tools wcow-tools check-contracts
uv run --package wcow-repo-tools wcow-tools generate-stubs --check
uv run --package wcow-repo-tools wcow-tools test-hygiene
uv run --package wcow-repo-tools wcow-tools ci-watch --sha <sha>
uv run --package wcow-repo-tools wcow-tools apifox add --name <名称> --method <方法> --path <路径> [--folder <目录>] [--header "K: V"] [--body <JSON|@文件>] [--pre-script <脚本|@文件>] [--post-script <脚本|@文件>]
uv run --package wcow-repo-tools wcow-tools apifox sync [--spec <OpenAPI 文件>]
cd services/platform-java && ./gradlew spotlessCheck test --max-workers=1
cd services/mcp-code-go && go test ./...
cd services/mcp-sandbox-rust && cargo test
pnpm --filter wcow-web test
```

## 5. 编码规范

- 需求确认与改动边界遵守 [docs/change-scope-spec.md](docs/change-scope-spec.md)：每条改动对应需求条目，未确认内容不得实施。
- 新增、移动或调整包结构遵守 [docs/project-structure-spec.md](docs/project-structure-spec.md)。
- Java 记录数据载体类名以 `Dto` 结尾，禁止 `*View`、`*Result`、`*Command` 等后缀；异常载体 `ProxyResult` 为上游响应包装，不对外暴露。
- Java 全局 Jackson `ObjectMapper` 由 `GatewayConfig` 提供单一 Bean，生产代码禁止自行 `new ObjectMapper()`。
- Java 字符串去空白统一 `String#strip()`，禁止 `String#trim()`；字符串判空用 `org.springframework.util.StringUtils`，集合判空用 `org.springframework.util.CollectionUtils`。
- Java 禁止 `import static` 引入常量；常量以 `XxxConstant.NAME` 引用。
- Java 接口与类不得保留无引用接口；单一实现且无跨模块调用不建接口。
- Java 代码与注释禁止出现未定内容（`待确认`、`待补充`、`TODO`）。
- Go 使用 `gofmt` 与 `golangci-lint` 默认规则，错误结构字段名固定 `code`、`message`、`traceId`、`retryable`。
- Python 使用 `ruff` 与 `mypy` 严格检查，类型注解完整，公开函数带返回类型。
- Rust 使用 2024 edition，`cargo fmt` 与 `clippy -D warnings` 零告警。
- TypeScript 严格模式，禁止 `any`，组件导出命名与文件名一致。
- 生成文件（`tools_gen.go`、`tools_gen.py`、`tools_gen.rs`、`ToolCatalogGen.java`）禁止手工修改，统一由 `wcow-tools generate-stubs` 产出。

## 6. 契约规则

- 四组契约目录：`contracts/common`、`contracts/mcp`、`contracts/events`、`contracts/http`，均带 `schemaVersion` 或版本声明。
- 契约冻结后变更必须递增 `schemaVersion`，执行 `wcow-tools generate-stubs` 重新生成四份工具清单，并同步更新各服务契约测试。
- 错误结构统一 `ErrorDto`：`code`、`message`、`traceId`、`retryable`、`details`；错误码枚举与 `ErrorCode.java` 一致。
- 事件六类：`task.started`、`agent.lifecycle`、`tool.called`、`tool.returned`、`human.waiting`、`task.finished`。
- MCP 协议统一版本 `2025-11-25`：`initialize` 校验 `params.protocolVersion`，其余请求校验 `MCP-Protocol-Version` 请求头，不匹配返回 400 `INVALID_ARGUMENT`。
- 规则细节见 [docs/contract-spec.md](docs/contract-spec.md)。

## 7. TDD 与测试规则

- 任何改动先设计测试边界、测试用例与测试计划，再写测试并确认失败，最后最小实现使其通过。
- 每次修改后只运行与改动相关的定向测试；全量测试仅在 CI 或明确要求时执行。
- 测试卫生门禁 `wcow-tools test-hygiene` 扫描五类语言测试文件，规则见 [docs/test-maintenance-spec.md](docs/test-maintenance-spec.md)；存在违规先清理再提交。
- 单元测试通过不等于交付完成：实现后按 [docs/acceptance-spec.md](docs/acceptance-spec.md) 在真实环境逐条验收，未验收不得交付。
- 禁止 mock 抛异常固化不可达兜底分支；测试必须断言可观测结果。
