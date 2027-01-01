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
- 10 篇模块详细文档统一存放在 `docs/modules/`，模块职责、路径或接口变化时同步更新对应文档。

| 任务类型 | 详细文档 |
| --- | --- |
| 模块详细文档（10 个模块） | [docs/modules/](docs/modules/) |
| 目录结构、服务边界、模块命名、依赖方向、ArchUnit 规则、编码约束 | [docs/project-structure-spec.md](docs/project-structure-spec.md) |
| 契约目录、错误码、事件、stub 生成与 `--check`、MCP 协议版本 | [docs/contract-spec.md](docs/contract-spec.md) |
| 方案编写（七节结构、格式、测试边界与用例、TDD） | [docs/plan-development-spec.md](docs/plan-development-spec.md) |
| 需求确认与改动边界（需求映射、改动分级、提问规则） | [docs/change-scope-spec.md](docs/change-scope-spec.md) |
| 测试卫生规则 A1/A2/A3/HY1 与门禁 | [docs/test-maintenance-spec.md](docs/test-maintenance-spec.md) |
| 真实环境接口验收与记录格式 | [docs/acceptance-spec.md](docs/acceptance-spec.md) |
| 环境职责、Compose、env 变量、依赖与版本规则、日志级别实现、配置格式规则、CI 任务与镜像推送 | [docs/engineering-spec.md](docs/engineering-spec.md) |
| 日志框架总体架构、契约字段、追踪传播、各服务实现结构、Vector/OpenObserve 配置与查询 | [docs/logging-spec.md](docs/logging-spec.md) |
| Redis key 命名前缀、类型、TTL、淘汰策略与变更规范 | [docs/redis-key-spec.md](docs/redis-key-spec.md) |
| RabbitMQ 交换机、队列、绑定、死信拓扑与加载机制 | [infra/rabbitmq/README.md](infra/rabbitmq/README.md) |
| 模块文档、关键代码注释、变更前文档影响评估与文档代码一致性 | [docs/documentation-spec.md](docs/documentation-spec.md) |
| 数据库迁移与库表说明（版本化 SQL 脚本，不引入 Flyway，说明只维护 `db/README.md`） | [db/README.md](db/README.md) |
| Apifox 同步 skill（接口改动完成后调用 `apifox check`/`apifox sync`） | [skills/apifox-sync/SKILL.md](skills/apifox-sync/SKILL.md) |

## 3. 硬性规则摘要

- 依赖与版本：固定版本、禁止预发布与浮动标签、按需最小化、开发依赖隔离，详见 [docs/engineering-spec.md](docs/engineering-spec.md)「依赖与版本规则」。
- 配置格式：可使用 YAML（`.yml`、`.yaml`）表达的配置一律使用 YAML，不使用 XML，详见 [docs/engineering-spec.md](docs/engineering-spec.md)「配置格式规则」。
- 需求确认与改动边界：每条改动对应需求条目，未确认内容不得实施，详见 [docs/change-scope-spec.md](docs/change-scope-spec.md)。
- 结构与编码：包结构、依赖方向、ArchUnit 与五语言编码约束，详见 [docs/project-structure-spec.md](docs/project-structure-spec.md)「编码约束」；Redis 访问统一经 `common.util.RedisUtil`，JSON 统一经 `common.serialization.JsonSerializer` 配置，禁止业务代码注入 RedisTemplate 或自建 JsonMapper；Java SQL 编写禁止字符串列名、SQL 字符串拼接与字符串 SQL 片段，统一 Lambda 条件构造，详见同文档「编码约束」SQL 编写条款。
- 契约：四组契约、错误与事件结构、MCP 协议版本 `2025-11-25` 与生成文件，详见 [docs/contract-spec.md](docs/contract-spec.md)。
- 测试与验收：TDD 顺序、定向测试、测试卫生门禁、真实环境验收，详见 [docs/plan-development-spec.md](docs/plan-development-spec.md)、[docs/test-maintenance-spec.md](docs/test-maintenance-spec.md)、[docs/acceptance-spec.md](docs/acceptance-spec.md)。
- 日志与文档：统一 JSON 日志与追踪、模块文档与注释要求，详见 [docs/logging-spec.md](docs/logging-spec.md)、[docs/documentation-spec.md](docs/documentation-spec.md)。
- Apifox 同步：接口新增、修改、删除完成后必须执行 `apifox sync` 并确认 `apifox check` 无差异；所有需要登录鉴权的接口契约必须引用 `components.parameters.Authorization`，`apifox sync` 会自动为其写入令牌提取与令牌失效自动刷新后置脚本（响应 401 或 403 触发），并为非 `application/json` 请求体写入显式 `Content-Type` 请求头；同步采用最小化更新，禁止全量导入 OpenAPI，仅脚本变化时只更新脚本字段，无变化接口不发起更新请求；同一脚本用于两个及以上接口时必须写入 Apifox 脚本库并由接口引用，单接口脚本保持内联；`.githooks/pre-commit` 在契约暂存时执行 `apifox check` 拦截未同步提交。
- Git 推送：任何情况下禁止执行 `git push` 或任何远程推送操作，只允许本地 `git add` 与 `git commit`，推送一律由用户手动执行；`.githooks/pre-push` 已加保护，仅交互终端手动推送放行，非交互环境拦截。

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
uv run --package wcow-repo-tools wcow-tools apifox check
cd services/platform-java && ./gradlew spotlessCheck test --max-workers=1
cd services/mcp-code-go && go test ./...
cd services/mcp-sandbox-rust && cargo test
pnpm --filter wcow-web test
```

## 8. 零警告与弃用治理

- 构建、测试、启动、运行全过程零警告：编译器、静态检查、包管理器、依赖库、容器启动日志出现 `WARN`、`Warning`、`DeprecationWarning` 均视为缺陷，必须修复根因后再提交。
- 禁止使用启用或抑制开关掩盖警告：不得添加 `--enable-native-access`、`--no-warnings`、`-Wno-*`、`-Xlint:-*`、`PYTHONWARNINGS`、`RUSTFLAGS` 降级、`-D` 开关、`@SuppressWarnings("deprecation")`、`#[allow(deprecated)]`、`//nolint`、`# noqa`、`eslint-disable` 等；只能移除产生警告的调用、依赖或配置。
- 禁止使用弃用能力：不得调用标记 `@Deprecated`、`deprecated`、`DeprecationWarning` 的 API、模块、导入路径或构建写法；依赖升级优先选择已迁移到新 API 的版本，无可用版本时锁定到未弃用的最后兼容版本，并在方案中记录版本与原因。
- 门禁：Java `-Xlint:deprecation -Xlint:unchecked -Werror` 与 Gradle `org.gradle.warning.mode=fail`；Python `pytest -W error`；Go `go vet` 与 golangci-lint（含 staticcheck）；Rust `cargo clippy --all-targets -- -D warnings`；Web 启动命令禁止警告抑制参数；compose 冒烟在 `up --wait` 后扫描 6 个业务服务启动日志，命中 `WARN`、`Warning`、`DeprecationWarning` 即失败。
