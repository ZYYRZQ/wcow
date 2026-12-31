# infra 模块文档

> 对应代码目录：`infra/`
> 最后核对日期：2026-12-31

## 1. 模块定位与职责边界

`infra` 负责本地与 CI 环境的容器编排、环境变量、日志采集配置与本地密钥目录约定。

- 负责：11 个服务的 Compose 基础编排与 dev/test/prod 覆盖文件、三份 `.env-*` 变量文件、Vector 采集与转发配置、RabbitMQ 拓扑定义与配置（`infra/rabbitmq/`）、`infra/secrets/` 密钥目录约定。
- 不负责：服务镜像构建内容（在各服务 Dockerfile）、CI 流程（在 `.github/workflows/ci.yml`）、应用日志格式化（在各服务代码）。
- 边界：`infra/secrets/` 仅 `.gitkeep` 入库，密钥文件不入库、不打入镜像。

## 2. 目录结构

```text
infra/
├── compose/
│   ├── docker-compose.yml              # 基础编排：11 个服务、wcow-edge/wcow-internal 网络、healthcheck、日志轮转
│   ├── docker-compose.dev.yml          # dev 覆盖：发布中间件与 OpenObserve 5080 端口、数据绑定、WCOW_ENV=dev
│   ├── docker-compose.test.yml         # test 覆盖：项目名 wcow-test、镜像 tag :test、WCOW_ENV=test
│   ├── docker-compose.prod.yml         # prod 覆盖：改用 ghcr.io 镜像、移除 build、restart: always
│   ├── .env-dev                        # dev 环境变量（含 WCOW_LOG_DIR、WCOW_DATA_DIR、WCOW_LOG_LEVEL、WCOW_GH_*）
│   ├── .env-test                       # test 环境变量（WCOW_LOG_DIR=../../logs、WCOW_LOG_LEVEL 等）
│   └── .env-prod                       # prod 占位（真实值部署前填写）
├── rabbitmq/
│   ├── definitions.json                # 拓扑定义：3 个交换机、3 个队列、4 条绑定（含 DLX 参数）
│   ├── rabbitmq.conf                   # 节点配置：仅禁止 guest 远程访问（loopback_users.guest=true）
│   ├── entrypoint.sh                   # 入口脚本：降权启动 broker，就绪后 import_definitions 幂等导入拓扑
│   └── README.md                       # 拓扑表、设计决策、加载机制与变更规范
├── secrets/
│   └── .gitkeep                        # 目录占位，密钥文件（openobserve.env、github-app.pem、apifox.json）不入库
└── vector/
    └── vector.yaml                     # Vector 0.64.0 采集配置：docker_logs → parse_wcow_logs → openobserve_logs
```

数据库迁移脚本位于仓库根目录 `db/`（`V1.0.0.sql` 与统一说明 `README.md`），`postgres` 服务将其只读挂载到 `/docker-entrypoint-initdb.d`，空库首次启动自动执行。

## 3. 关键入口与处理流程

- 基础编排 `docker-compose.yml`：项目名 `wcow`；11 个服务为 `postgres`、`redis`、`rabbitmq`、`platform-app`、`orchestrator`、`mcp-code`、`mcp-intel`、`mcp-sandbox`、`web`、`openobserve`、`vector`。
- 网络：`wcow-edge`（`platform-app`、`web`）与 `wcow-internal`（其余内部服务及 `platform-app`）。
- 标签与日志：6 个业务服务带 `labels.wcow.service=<服务名>` 供 Vector 采集；全部服务统一 `TZ=Asia/Shanghai` 与 `json-file` 日志轮转（`max-size=10m`、`max-file=3`）。
- 依赖关系：`platform-app` → postgres/redis/rabbitmq（healthy）+ mcp-code/mcp-intel/mcp-sandbox（healthy）+ vector（started）；`orchestrator` → platform-app（healthy）+ vector（started）；`web` → platform-app（healthy）+ vector（started）；`mcp-code`/`mcp-intel`/`mcp-sandbox` → vector（started）；`vector` → openobserve（started）。
- 健康检查：11 个服务均配置 healthcheck（`pg_isready`、`redis-cli ping`、`rabbitmq-diagnostics ping`、`curl`/`wget`/Python 标准库请求各服务健康端点、OpenObserve `/openobserve --version`、Vector `8686/health`）。
- PostgreSQL 初始化：`postgres` 服务只读挂载 `../../db` 到 `/docker-entrypoint-initdb.d`，空 PGDATA 首次启动按文件名顺序执行 `*.sql`；已有数据目录不自动重跑，手工执行命令见 `db/README.md` 与 `docs/engineering-spec.md` 第 2 节。
- Redis 启动与持久化：基础编排固定 `--requirepass ${REDIS_PASSWORD:-wcow} --appendonly yes --appendfsync everysec --maxmemory 256mb --maxmemory-policy noeviction`，AOF 全环境开启且写满内存报错不淘汰；dev 覆盖只挂载 `${WCOW_DATA_DIR}/redis` 到 `/data`，不再覆盖 `command`；key 规范见 `docs/redis-key-spec.md`。
- RabbitMQ 拓扑初始化：基础编排将 `infra/rabbitmq/definitions.json`、`rabbitmq.conf`、`entrypoint.sh` 只读挂载到 `/etc/rabbitmq/`；`entrypoint.sh` 降权启动 broker，`rabbitmqctl await_startup` 等待节点就绪后执行 `rabbitmqctl import_definitions` 幂等导入 `wcow.task` / `wcow.event` / `wcow.dlx` 交换机，`wcow.task` / `wcow.event` 队列（DLX 指向 `wcow.dlx`，rk 分别为 `task` / `event`），`wcow.dlq` 死信队列与 4 条绑定；不使用 `management.load_definitions`（该项会跳过默认用户与 vhost 初始化，导致 `RABBITMQ_DEFAULT_*` 失效）；dev 持久化 mnesia，test 随 `down -v` 重建后重新导入。
- Vector 采集链路：`docker_logs` 源按 `include_labels: [wcow.service]` 采集 → `parse_wcow_logs` remap 校验白名单（6 个服务，否则 `abort`），`parse_json` 成功则以业务 JSON 为根对象并覆盖 `service`、附加 `containerName`，失败则生成 `level=ERROR`、`parseError=true` 的 fallback → HTTP sink 以 Basic 认证（`${ZO_ROOT_USER_EMAIL}`/`${ZO_ROOT_USER_PASSWORD}`）POST 到 `http://openobserve:5080/api/default/wcow-logs/_multi`，`newline_delimited` JSON，磁盘缓冲 `max_size=268435488`、`when_full=drop_newest`。

## 4. 配置项与环境变量

| 变量 | 作用 | dev | test | prod |
| --- | --- | --- | --- | --- |
| `WCOW_ENV` | 运行环境标识 | `dev` | `test` | `prod` |
| `POSTGRES_DB` / `POSTGRES_USER` / `POSTGRES_PASSWORD` | PostgreSQL 配置 | `wcow` | `wcow` | 占位 |
| `REDIS_PASSWORD` | Redis 访问密码 | `wcow` | `wcow` | 占位 |
| `RABBITMQ_DEFAULT_USER` / `RABBITMQ_DEFAULT_PASS` | RabbitMQ 账号密码 | `wcow` | `wcow` | 占位 |
| `WCOW_IMAGE_TAG` | 镜像标签（prod 使用） | `dev` | `test` | 占位 |
| `WCOW_LOG_DIR` | 日志数据绑定目录（`vector`、`openobserve` 子目录） | `D:\project\wcow\logs` | `../../logs` | `/var/log/wcow` |
| `WCOW_DATA_DIR` | 中间件数据绑定目录（仅 dev） | `E:/software/wcow` | 不使用 | 不使用 |
| `WCOW_LOG_LEVEL` | 6 个业务服务日志级别阈值 | `INFO` | `INFO` | `INFO` |
| `WCOW_GH_APP_ID` / `WCOW_GH_INSTALLATION_ID` / `WCOW_GH_PRIVATE_KEY_FILE` / `WCOW_GH_REPO` | `wcow-tools ci-watch` 配置 | 已填/占位 | 占位 | 占位 |

| 配置项 | 默认值 | 作用 | 来源文件 |
| --- | --- | --- | --- |
| redis `command` | `--appendonly yes --appendfsync everysec --maxmemory 256mb --maxmemory-policy noeviction` | AOF 每秒刷盘、内存上限 256mb 且禁止淘汰 | `docker-compose.yml`（redis） |
| `loopback_users.guest` | `true` | 禁止 guest 从非本机登录 | `infra/rabbitmq/rabbitmq.conf` |
| rabbitmq `entrypoint` | `/bin/sh /etc/rabbitmq/entrypoint.sh` | 启动 broker 并在节点就绪后导入拓扑定义 | `docker-compose.yml`（rabbitmq） |
| `VECTOR_DANGEROUSLY_ALLOW_ENV_VAR_INTERPOLATION` | `true` | Vector 0.64 开启环境变量插值以读取凭据 | `docker-compose.yml`（vector） |
| `ZO_COMPACT_DATA_RETENTION_DAYS` | `7` | OpenObserve 数据保留天数 | `docker-compose.yml`（openobserve） |
| `ZO_COMPACT_PARQUET_COMPRESSION` | `zstd` | OpenObserve Parquet 压缩算法 | 同上 |
| `ZO_TELEMETRY` | `false` | 关闭 OpenObserve 遥测 | 同上 |
| `api.address`（Vector） | `0.0.0.0:8686` | Vector 健康检查与管理 API | `infra/vector/vector.yaml` |

- 环境变量文件与 compose 同目录，通过 `--env-file` 加载；`.env-dev`、`.env-test` 填本地默认值，`.env-prod` 仅占位。
- OpenObserve 凭据在 `infra/secrets/openobserve.env`（`ZO_ROOT_USER_EMAIL`、`ZO_ROOT_USER_PASSWORD`），由 `openobserve` 与 `vector` 通过 `env_file` 读取；CI 与本地脚本在缺失时自动生成。

## 5. 依赖关系

- `docker compose` CLI 与 Docker Engine。
- 镜像：`pgvector/pgvector:pg18`、`redis:8-alpine`、`rabbitmq:4-management`、`openobserve/openobserve:v1.3.0`、`timberio/vector:0.64.0-alpine` 以及 6 个业务服务本地构建或 GHCR 镜像。
- 配置测试依赖 `tools/repo-tools/tests/test_vector_config.py`。

## 6. 对外契约与接口

- 端口发布：基础编排仅发布 `web:3000`、`platform-app:8080`；dev 覆盖额外发布 `postgres:5432`、`redis:6379`、`rabbitmq:5672/15672`、`openobserve:5080`；test 与 prod 不发布中间件端口。
- 日志采集契约：`contracts/common/log.schema.json`（6 个 service 白名单、必填字段）。
- OpenObserve 实际 stream 名为 `wcow_logs`（配置中的 `wcow-logs` 被归一为小写），查询字段 `traceid`、`step`、`timestamp` 为小写。

## 7. 日志与错误处理

- 容器日志由 Docker `json-file` 驱动首层落盘与轮转（单容器 30MB，11 容器合计不超过 330MB）。
- Vector 解析失败行生成 `level=ERROR`、`parseError=true` 的 fallback 结构，不丢弃原文。
- Vector 磁盘缓冲写满策略 `drop_newest`，避免阻塞采集。
- OpenObserve 数据目录 `${WCOW_LOG_DIR}/openobserve`，Vector 数据目录 `${WCOW_LOG_DIR}/vector`。

## 8. 测试与门禁

- 测试文件：`tools/repo-tools/tests/test_vector_config.py`，解析 Vector 配置、三份 compose 覆盖文件与三份 env 文件，校验采集链路、白名单、日志轮转、存储绑定与密钥隔离。
- 定向命令：

```bash
uv run --package wcow-repo-tools pytest tools/repo-tools/tests/test_vector_config.py
uv run --package wcow-repo-tools wcow-tools smoke-compose
```

## 9. 变更注意事项

- 新增业务服务需同步：compose 服务定义与 `wcow.service` 标签、`vector.yaml` 的 `allowed` 白名单、`log.schema.json` 的 service 枚举、`docs/logging-spec.md`、`test_vector_config.py`。
- 所有镜像必须使用固定版本标签，禁止 `latest`、`stable` 等浮动标签。
- 密钥文件禁止写入 env 文件明文、禁止提交 git、禁止打入镜像；只能放 `infra/secrets/`。
- OpenObserve 镜像为 distroless，healthcheck 使用 `/openobserve --version`。
- Vector 0.64 默认关闭环境变量插值，需保留 `VECTOR_DANGEROUSLY_ALLOW_ENV_VAR_INTERPOLATION=true`。
- 修改 `depends_on` 条件时同步 `docs/engineering-spec.md` 第 2 节与 `README.md` 4.1。
- 修改 `infra/rabbitmq/definitions.json` 时同步 `infra/rabbitmq/README.md` 与本文件第 4 节；已存在队列的 `arguments` 变更经幂等导入不生效，需删除队列重建。
- 修改 Redis 启动参数或 Redis key 注册表时同步 `docs/redis-key-spec.md` 与本文件第 3、4 节。
- 修改 `db/` 迁移脚本时同步 `db/` 同名说明文档与 `docs/engineering-spec.md`、`README.md`；已发布版本禁止修改，结构变更新增版本文件。

## 10. 关联文档

- [AGENTS.md](../../AGENTS.md)
- [docs/engineering-spec.md](../engineering-spec.md)
- [docs/logging-spec.md](../logging-spec.md)
- 契约：`contracts/common/log.schema.json`
