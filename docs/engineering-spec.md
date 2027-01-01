# 工程与环境规范

## 1. 环境职责

| 环境 | 用途 | 中间件端口 | 镜像来源 |
| --- | --- | --- | --- |
| dev | 本地开发调试，中间件数据绑定到 `E:\software\wcow` 保留 | 发布 postgres、redis、rabbitmq 与 openobserve 5080 端口 | 本地构建 |
| test | Compose 冒烟与验收 | 不发布 | 本地构建，tag `:test` |
| prod | 配置占位 | 不发布 | `ghcr.io/wcow/<service>:${WCOW_IMAGE_TAG}` |

## 2. Compose 启动

- base：`infra/compose/docker-compose.yml`，项目名 `wcow`（容器名形如 `wcow-web-1`，test 环境由覆盖文件改为 `wcow-test`），11 个容器：`postgres`、`redis`、`rabbitmq`、`platform-app`、`orchestrator`、`mcp-code`、`mcp-intel`、`mcp-sandbox`、`web`、`openobserve`、`vector`。
- 网络：`wcow-edge`（web、platform-app）与 `wcow-internal`（platform-app、orchestrator、mcp-code、mcp-intel、mcp-sandbox、postgres、redis、rabbitmq、openobserve、vector）。
- 6 个业务服务带 `wcow.service=<服务名>` 标签供 Vector 采集；全部 11 个服务统一 `TZ=Asia/Shanghai` 与 `json-file` 日志轮转（`max-size=10m`、`max-file=3`）。
- 仅发布 `web:3000`、`platform-app:8080`；mcp 三服务无 `ports`。
- 全部 11 个服务均配置 healthcheck，`depends_on` 依赖条件分两类：
  - 中间件与上游就绪依赖使用 `condition: service_healthy`：`platform-app` → postgres/redis/rabbitmq 与 mcp-code/mcp-intel/mcp-sandbox；`web` → platform-app；`orchestrator` → platform-app。
  - 日志采集链路使用 `condition: service_started`：6 个业务服务 → vector、`vector` → openobserve；采集链路不阻塞业务启动，Vector 自带重连。
- `up --wait` 会等待全部 11 个服务的 healthcheck 通过，与 `depends_on` 条件无关。
- Redis 启动参数：基础编排 `redis` 服务固定启动参数 `--requirepass ${REDIS_PASSWORD:-wcow} --appendonly yes --appendfsync everysec --maxmemory 256mb --maxmemory-policy noeviction`，AOF 全环境开启；dev 覆盖仅追加数据目录绑定，不再覆盖 `command`。
- RabbitMQ 拓扑声明：基础编排 `rabbitmq` 服务将 `infra/rabbitmq/definitions.json`、`rabbitmq.conf`、`entrypoint.sh` 只读挂载到 `/etc/rabbitmq/`，入口脚本启动 broker 并等待节点就绪后执行 `rabbitmqctl import_definitions` 幂等导入 `wcow.task`、`wcow.event`、`wcow.dlx` 交换机与 `wcow.task`、`wcow.event`、`wcow.dlq` 队列及绑定（不使用 `management.load_definitions`，避免跳过默认用户初始化导致环境变量账号失效）；详细拓扑与变更规范见 `infra/rabbitmq/README.md`。
- PostgreSQL 初始化：`postgres` 服务将仓库 `db/` 只读挂载到 `/docker-entrypoint-initdb.d`，空 PGDATA 首次启动按文件名顺序自动执行 `*.sql`（当前 `db/V1.0.0.sql`），已有数据目录不自动重跑；已有实例手工执行：

```bash
docker compose --env-file infra/compose/.env-dev -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.dev.yml exec postgres psql -U wcow -d wcow -v ON_ERROR_STOP=1 -f /docker-entrypoint-initdb.d/V1.0.0.sql
```

```bash
docker compose --env-file infra/compose/.env-test -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.test.yml up -d --build --wait
uv run --package wcow-repo-tools wcow-tools smoke-compose
docker compose --env-file infra/compose/.env-test -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.test.yml down -v
```

## 3. env 变量清单

| 变量 | 说明 |
| --- | --- |
| `WCOW_ENV` | 环境标识 `dev` / `test` / `prod` |
| `POSTGRES_DB` | 数据库名 |
| `POSTGRES_USER` | 数据库用户 |
| `POSTGRES_PASSWORD` | 数据库密码 |
| `REDIS_PASSWORD` | Redis 密码 |
| `RABBITMQ_DEFAULT_USER` | RabbitMQ 用户 |
| `RABBITMQ_DEFAULT_PASS` | RabbitMQ 密码 |
| `WCOW_IMAGE_TAG` | 镜像标签，prod 使用 |
| `WCOW_LOG_DIR` | 日志数据绑定目录，dev 为 `D:\project\wcow\logs`，test 为 `../../logs`，prod 为 `/var/log/wcow` |
| `WCOW_LOG_LEVEL` | 6 个业务服务的日志级别阈值，可选 `DEBUG`/`INFO`/`WARN`/`ERROR`，未设置默认 `INFO`，非法值回退 `INFO` |
| `WCOW_DATA_DIR` | 中间件数据绑定目录，仅 dev 使用，为 `E:/software/wcow`，test 与 prod 不使用 |
| `MAIL_HOST` / `MAIL_PORT` / `MAIL_USERNAME` / `MAIL_PASSWORD` | `platform-app` SMTP 配置，按需注入；未配置 `MAIL_HOST` 时启动不失败、发信返回 502，真实密码不得提交仓库 |
| `WEB_INVITE_URL` | `platform-app` 邀请邮件中的前端加入链接，缺省 `http://localhost:3000/invite` |

- 环境变量文件与 compose 同目录：`infra/compose/.env-dev`、`infra/compose/.env-test`、`infra/compose/.env-prod`，启动时通过 `--env-file` 指定。
- `.env-dev`、`.env-test` 填写本地默认值；`.env-prod` 仅占位，真实密钥不得提交仓库；本地临时覆盖文件 `.env` / `.env.*` 不入库。
- OpenObserve 账号密码放在 `infra/secrets/openobserve.env`（含 `ZO_ROOT_USER_EMAIL`、`ZO_ROOT_USER_PASSWORD` 两行），由 `openobserve` 与 `vector` 通过 `env_file` 读取，不写入 env 文件且不入库。CI 的 `compose-smoke` job 与本地脚本 `scripts/ci-local.sh --compose` / `scripts/ci-local.ps1 -Compose` 在文件缺失时用 `openssl rand -hex 16` 拼接固定后缀自动生成，已存在时不覆盖；本地手工执行 Compose 前需先按 README 4.2 创建该文件。
- 日志数据目录由 `WCOW_LOG_DIR` 决定：dev 为 `D:\project\wcow\logs`（下含 `vector` 与 `openobserve` 两个子目录），test 为 `../../logs`（相对 `infra/compose/`），prod 为 `/var/log/wcow`；test 冒烟结束后清理 `logs/`，dev 日志保留。

## 4. CI 任务与门禁

| job | 内容 |
| --- | --- |
| `contracts` | uv sync、pytest、`check-contracts`、`generate-stubs --check` |
| `hygiene` | `wcow-tools test-hygiene` |
| `java` | setup-java 25，Gradle 弃用告警视为失败（`org.gradle.warning.mode=fail`），编译开启 `-Xlint:deprecation -Xlint:unchecked -Werror`，`./gradlew spotlessCheck test --max-workers=1` |
| `python` | orchestrator 与 mcp-intel 的 ruff、mypy、pytest（`-W error`） |
| `go` | gofmt 检查、golangci-lint、go test |
| `rust` | cargo fmt --check、clippy -D warnings、cargo test |
| `web` | pnpm lint、typecheck、test、build |
| `compose-smoke` | compose up --build --wait、6 个业务服务启动日志零警告扫描（命中 `WARN`/`Warning`/`DeprecationWarning` 即失败）、smoke-compose、down -v |
| `images` | 仅 main 分支，构建并推送 ghcr 镜像，无部署步骤 |

## 5. 镜像构建推送规则

- 仅 `main` 分支执行 `images` job；使用 `docker/build-push-action` 推送 `ghcr.io/wcow/<service>:<tag>`。
- 不包含任何部署步骤。
- 服务 Dockerfile 均为多阶段构建，运行镜像仅含运行必需内容。

## 6. 日志输出

- 日志框架总体架构、各服务实现结构、Vector 与 OpenObserve 配置详见 [docs/logging-spec.md](logging-spec.md)。
- 所有服务日志输出 stdout 单行 JSON，遵守 `contracts/common/log.schema.json`：字段 `timestamp`、`level`、`service`、`logger`、`message`，可选 `traceId`、`step`、`error`，不输出 `env`。
- 时间戳在日志打印时刻生成，固定 `+08:00` 毫秒格式；宿主机与全部 11 个容器统一时区 `Asia/Shanghai`，宿主机开启 NTP（Linux `systemd-timesyncd`/`chrony`，Windows `w32time`）。
- 链路追踪通过 `X-Trace-Id` 与 `X-Trace-Step` 请求头透传：入口生成或复用 traceId，非法 step 归一为 1，下游调用 step 加 1；响应头回写同值，HTTP 错误响应体仅 `message`，`traceId` 由 `X-Trace-Id` 响应头回写；MCP 错误 `ErrorDto.traceId` 与当前请求一致。
- Java 统一使用 Log4j2 与自定义 JSON Layout，排除 Logback；Go 使用 `log/slog` 自定义 Handler；Python 使用统一 `JsonFormatter`；Rust 使用 `tracing-subscriber` 自定义 `JsonLogFormatter`；Web 通过 `node --import ./server-logger.mjs` 包装 `console` 输出。
- Vector 0.64.0 从 Docker 日志按 `wcow.service` 标签采集 6 个业务服务日志，解析 JSON 并附加 `containerName`，非 JSON 行生成 `level=ERROR`、`parseError=true` 的 fallback 结构，写入 OpenObserve v1.3.0 的 `wcow-logs` stream（OpenObserve 实际 stream 名为 `wcow_logs`）。
- 存储：服务日志不落文件；Docker 容器日志由 `json-file` 按 10MB×3 轮转（单容器 30MB，11 容器合计不超过 330MB）；Vector 磁盘缓冲 `${WCOW_LOG_DIR}/vector` 上限 256MB，写满 `drop_newest`；OpenObserve 数据绑定 `${WCOW_LOG_DIR}/openobserve`，预算 20GB，保留 7 天（`ZO_COMPACT_DATA_RETENTION_DAYS=7`）。
- 压缩：OpenObserve 使用 Parquet 列式存储与 zstd 压缩（`ZO_COMPACT_PARQUET_COMPRESSION=zstd`），不自行实现哈夫曼编码，不生成 zip/tar 日志压缩包。
- 查询：时间路线按 `timestamp` 升序浏览；业务路线按 `traceId` 过滤后 `ORDER BY "step" ASC, "timestamp" ASC`；OpenObserve 将字段名归一为小写，实际 SQL 使用 `traceid`。
- 测试环境冒烟结束后删除 `logs/` 目录，避免测试日志残留；dev 日志保留在 `D:\project\wcow\logs`。

### 6.1 日志级别使用规则

级别判定按"对谁有什么行动价值"分级，不按代码位置、开发者主观感受或临时调试习惯选择。`log.schema.json` 仅允许 `DEBUG`、`INFO`、`WARN`、`ERROR` 四级，各服务阈值由环境变量 `WCOW_LOG_LEVEL` 控制，默认 `INFO`，服务启动时在 INFO 日志中输出当前生效级别。

实现位置：Java 在 `log4j2-spring.yaml` 通过系统属性 `wcow.log.level` 设置 Root 级别，启动入口调用 `platform-java` 的 `LogLevelResolver` 解析 `WCOW_LOG_LEVEL` 并写入；Python 在 `logging_setup.py` 的 `resolve_log_level` 与 `configure_logging`；Go 在 `internal/logging/logging.go` 的 `ResolveLevel` 与 `New`；Rust 在 `src/logging.rs` 的 `resolve_log_filter_from` 与 `init_logging`（优先级 `WCOW_LOG_LEVEL` > `RUST_LOG` > `info`）；Web 在 `server-log-format.mjs` 的 `resolveLogLevel`/`shouldLog` 与 `server-logger.mjs` 加载时输出。

| 级别 | 定位 | 必须使用的场景 | 禁止使用的场景 |
| --- | --- | --- | --- |
| `DEBUG` | 仅开发与排障诊断，默认不输出 | 请求/响应报文摘要、状态机内部分支与迁移细节、缓存命中/未命中、重试的中间过程、校验逐项结果、外部调用原始参数（脱敏后） | 正常业务流程里程碑、启动/关闭、请求完成摘要、任何需要运维在生产直接看到的结论 |
| `INFO` | 正常生命周期与关键业务里程碑，生产默认开启 | 服务启动、配置加载结果、监听地址与端口、关闭；请求处理完成摘要（method、path、status、duration）；任务与步骤开始/结束；状态流转关键节点；外部依赖调用成功摘要；后台任务调度与完成 | 循环/逐条明细、高频心跳与健康检查（成功时）、同一请求多阶段重复摘要、预期内可恢复异常 |
| `WARN` | 可恢复、已降级或违反预期但仍继续，需要关注但不要求立即人工介入 | 重试后成功或达到重试上限、降级兜底生效、配置缺失使用默认值、客户端请求参数非法被拒绝（400/404/409/422/429 等预期内错误）、限流或超时后恢复、弃用能力被调用、非致命数据异常已跳过 | 需要人工立即介入的故障（应 ERROR）、只做中间诊断的过程细节（应 DEBUG）、已被上层统一处理并记录过的同一错误重复记录 |
| `ERROR` | 失败且需要人工介入或触发告警 | 未捕获异常、依赖不可用导致处理失败、持久化失败、契约校验失败阻断启动、后台任务非预期终止、数据一致性破坏 | 预期内客户端错误、已通过重试/降级恢复的错误、仅在 DEBUG 才需要看到的内部细节、无 `error` 对象的空泛错误信息 |

- 单次请求内同类错误只在最外层边界（全局异常处理、任务/消息处理外层）记录一次 ERROR，并带 `error` 对象（`type`、`message`，`stack` 可选）与 `traceId`；内层只透传或降为 DEBUG，不得捕获后又抛出让每层重复记录。
- 预期内异常响应（4xx 与业务校验失败）记 WARN，不记 ERROR；5xx 与内部故障记 ERROR。禁止以 ERROR 级别记录已恢复的错误。
- 不允许静默吞错：被捕获后不再抛出的非预期异常必须至少记 WARN；影响结果或需人工处理的必须记 ERROR。
- 日志内容按级别惰性构造：DEBUG 级的大对象序列化、字符串拼接必须先判断级别或使用参数化占位，避免关闭 DEBUG 时仍产生序列化开销。
- 同一事件只输出一条日志、只属于一个级别，禁止为"保留明细"在多级别重复输出。
- 任何级别都禁止输出密钥、token、cookie、`Authorization`、密码、连接串凭据及未经脱敏的个人敏感信息，DEBUG 也不例外。
- 日志级别不得硬编码在业务分支中切换（如 `if env==prod` 才打印 INFO），统一由 `WCOW_LOG_LEVEL` 阈值过滤。

## 7. CI 监测与本地密钥

- `wcow-tools ci-watch --sha <sha>` 通过 GitHub App 认证跟踪提交对应的 Actions 运行，配置项 `WCOW_GH_*` 放在 `infra/compose/.env-dev`，进程环境变量优先。
- 密钥统一放 `infra/secrets/`，目录入库（`.gitkeep`），目录内密钥文件不入库且加入 `.dockerignore`；读取时校验路径必须位于 `infra/secrets/`。
- JWT 密钥放 `infra/secrets/jwt.env`（两行 `JWT_ACCESS_SECRET`、`JWT_REFRESH_SECRET`，由 `openssl rand -base64 48` 生成，48 字节 ≥ 32 字节下限），由 `platform-app` 通过 `env_file` 读取；CI 的 `compose-smoke` job 与本地脚本在文件缺失时自动生成，已存在时不覆盖。
- 监测输出只写入 `temp/ci/<run_id>/`（`summary.json`、`summary.md`、失败 job 日志），程序只写不读；`temp/` 仅存放一次性内容。
- 推送触发由 `.githooks/pre-push` 后台启动 watcher，启用方式：`git config core.hooksPath .githooks`。
- 契约暂存时由 `.githooks/pre-commit` 执行 `wcow-tools apifox check`，未同步或校验失败时拦截提交。

## 8. 依赖与版本规则

- 依赖、基础镜像与 CI 运行环境一律使用固定版本号，禁止 `latest`、`stable` 等浮动标签；禁止 `SNAPSHOT`、`Alpha`、`Beta`、`RC`、`Milestone` 等预发布版本。
- 固定版本选择当前项目技术栈兼容的最新稳定版本，优先级：兼容 > 最新 > 稳定。
- 引入依赖或包按需、最小化：先确认现有依赖与标准库无法实现，不为单一小功能引入整套库。
- 依赖只开启实际用到的能力（如 Cargo features、starter 粒度），禁止全量特性。
- 仅开发或测试期使用的依赖放入开发依赖组（Python `[dependency-groups].dev`、Web `devDependencies`、Gradle `testImplementation`），不得进入运行时依赖。
- 已无引用的依赖必须移除；新增依赖前核对传递依赖，排除未使用、重复或冲突的传递依赖。
- Java 侧版本由根 `build.gradle` 的 Spring Boot 插件与 dependency-management 统一管理，构建脚本不写依赖版本号。

## 9. 配置格式规则

- 可使用 YAML（`.yml`、`.yaml`）表达的配置一律使用 YAML，不使用 XML。
- 仅目标框架、工具或库不支持 YAML 配置时允许使用 XML，并在对应模块文档记录原因。
- 扩展名沿用目标工具约定，不因本规则重命名已有 YAML 文件。
- 解析 YAML 配置所需的依赖按第 8 节规则引入，Java 侧版本由 Spring Boot BOM 管理，构建脚本不写版本号。
- 全仓检查命令：`git ls-files | grep -i '\.xml$'`，输出必须为空或仅为工具不支持 YAML 的配置文件。
