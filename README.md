# wcow

## 1. 项目简介

`wcow` 是面向 AI 辅助研发的多语言 Monorepo，S1 阶段完成契约冻结与工程基建，包含：

- 四组冻结契约：统一错误、MCP 工具、事件流、HTTP OpenAPI。
- 6 个业务服务：`platform-app`、`orchestrator`、`mcp-code`、`mcp-intel`、`mcp-sandbox`、`web`。
- 日志链路：6 个业务服务输出统一 JSON 日志，经 Vector 采集到 OpenObserve 存储与查询，与中间件、日志服务合计 11 个容器。
- Next.js 前端：用模拟事件渲染六类事件。
- 工具链 `wcow-tools`：契约校验、四语言 stub 生成、测试卫生扫描、Compose 冒烟、CI 监测、Apifox 同步。
- Docker Compose 四套环境覆盖文件与 GitHub Actions CI/CD。

> 当前为骨架阶段：业务 REST 接口只在 OpenAPI 中声明；MCP 工具统一返回 `NOT_IMPLEMENTED` 错误；前端使用模拟事件。

## 2. 技术栈

| 领域            | 版本基线                                                                        |
| --------------- | ------------------------------------------------------------------------------- |
| Java 平台       | Java 25 LTS + Spring Boot 4.0.11 + Gradle 9.9.2 Wrapper + Spotless              |
| 编排 / 算法 MCP | Python 3.13 + uv + FastAPI + FastMCP 2.x                                        |
| 代码检索 MCP    | Go 1.25 + 官方 MCP Go SDK                                                       |
| 沙箱 MCP        | Rust 2024 edition + rmcp 3.17 + tokio + axum                                    |
| Web             | Next.js 16 + React 19 + TypeScript + pnpm 10 + Node 24                          |
| 中间件          | pgvector/pgvector:pg18、redis:8-alpine、rabbitmq:4-management                   |
| 日志            | 统一 JSON 日志契约、Java Log4j2、Vector 0.64.0、OpenObserve v1.3.0、Web node 包装 console |
| 测试            | JUnit 5 + ArchUnit、pytest、go test、cargo test、Vitest + Testing Library + ajv |

## 3. 目录结构

```text
wcow/
├── AGENTS.md                    # 开发规范总入口
├── README.md                    # 项目介绍与启动/CI 脚本
├── docs/                        # SDD 规范文档
│   ├── logging-spec.md          # 日志框架设计与查询说明
│   └── modules/                 # 10 个模块详细文档
├── db/                          # 版本化数据库迁移脚本与统一说明
│   ├── README.md                # 迁移说明、表结构、分区管理与索引重建命令
│   └── V1.0.0.sql               # PG 初始化 SQL：扩展、9 张表、事件分区、索引与注释
├── contracts/                   # 四组冻结契约
│   ├── common/                  # 统一错误、日志 schema 与样例
│   ├── mcp/                     # 工具元 schema 与 12 个工具描述符
│   ├── events/                  # 事件信封、六类载荷、AsyncAPI
│   └── http/                    # OpenAPI 3.1
├── tools/repo-tools/            # wcow-tools 工具链
├── services/
│   ├── platform-java/           # 单一 Gradle 项目，含平台应用与 MCP 代理
│   ├── mcp-code-go/             # :9101
│   ├── mcp-intel-python/        # :9102
│   ├── mcp-sandbox-rust/        # :9103
│   ├── orchestrator-python/     # :8000
│   └── web/                     # :3000
├── infra/
│   ├── compose/                 # base / dev / test / prod 编排与 .env-dev / .env-test / .env-prod
│   ├── rabbitmq/                # RabbitMQ 拓扑声明（definitions.json、rabbitmq.conf、entrypoint.sh）与拓扑说明 README.md
│   ├── vector/vector.yaml       # Vector 采集与转发配置
│   └── secrets/                 # 本地密钥目录（仅 .gitkeep 入库）
├── scripts/                     # 本地 CI 脚本 ci-local.sh / ci-local.ps1
├── .githooks/pre-commit         # 契约暂存时校验 Apifox 同步
├── .githooks/pre-push           # 推送触发 CI 监测
└── .github/workflows/ci.yml     # GitHub Actions CI/CD
```

## 4. 启动顺序

### 4.1 依赖关系

`depends_on` 分两类：中间件与上游就绪使用 `service_healthy`，日志采集链路使用 `service_started`（不阻塞业务启动，Vector 自带重连）：

```text
postgres / redis / rabbitmq ─┐
mcp-code :9101 ──────────────┤
mcp-intel :9102 ─────────────┼─→ platform-app :8080 ─→ web :3000
mcp-sandbox :9103 ───────────┘        └────────────────→ orchestrator :8000

openobserve :5080 ─→ vector ─(service_started)→ 6 个业务服务
```

1. 中间件与日志存储：`postgres`、`redis`、`rabbitmq`、`openobserve`
2. MCP 三服务与采集器：`mcp-code`、`mcp-intel`、`mcp-sandbox`、`vector`
3. 平台主服务：`platform-app`（等待三个中间件与三个 MCP 服务健康，同时承接 MCP 代理与健康检查）
4. 编排服务：`orchestrator`（等待 `platform-app` 健康）
5. 前端：`web`（等待 `platform-app` 健康）
6. 冒烟验证：`wcow-tools smoke-compose`（`up --wait` 会等待全部 11 个服务健康）

### 4.2 方式一：Docker Compose 一键启动（推荐）

环境变量文件与 compose 文件放在同一目录 `infra/compose/`，按环境区分：

| 文件                      | 环境 | 说明                                                 |
| ------------------------- | ---- | ---------------------------------------------------- |
| `infra/compose/.env-dev`  | dev  | 已填本地默认值，启动时用 `--env-file` 加载           |
| `infra/compose/.env-test` | test | 已填测试默认值，启动时用 `--env-file` 加载           |
| `infra/compose/.env-prod` | prod | 生产占位，部署前逐项填写真实值，真实密钥不得提交仓库 |

PostgreSQL 首次以空 PGDATA 启动时会自动执行 `db/` 下的 `V1.0.0.sql`（`postgres` 服务将仓库 `db/` 只读挂载到 `/docker-entrypoint-initdb.d`，按文件名顺序执行 `*.sql`），已有数据目录不会自动重跑；已有实例手工执行迁移：

```bash
docker compose --env-file infra/compose/.env-dev -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.dev.yml exec postgres psql -U wcow -d wcow -v ON_ERROR_STOP=1 -f /docker-entrypoint-initdb.d/V1.0.0.sql
```

#### dev 环境（发布中间件端口，项目名 `wcow`，便于本地调试）

前置：准备 OpenObserve 凭据（`infra/secrets/openobserve.env` 不入库，首次需手动创建；已存在时不要覆盖，否则会重置登录密码）。

bash：

```bash
mkdir -p infra/secrets
printf 'ZO_ROOT_USER_EMAIL=root@wcow.local\nZO_ROOT_USER_PASSWORD=%sAa1!\n' "$(openssl rand -hex 16)" > infra/secrets/openobserve.env
```

PowerShell：

```powershell
New-Item -ItemType Directory -Force -Path infra/secrets | Out-Null
$password = "$([guid]::NewGuid().ToString('N'))Aa1!"
Set-Content -Path infra/secrets/openobserve.env -Value @(
    "ZO_ROOT_USER_EMAIL=root@wcow.local"
    "ZO_ROOT_USER_PASSWORD=$password"
) -Encoding ascii
```

启动（一行命令）：

```bash
docker compose --env-file infra/compose/.env-dev -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.dev.yml up -d --build --wait
```

仅重建并重启 5 个业务服务镜像（`web` 与中间件不动）：

```powershell
docker compose --env-file infra/compose/.env-dev -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.dev.yml up -d --build --wait platform-app orchestrator mcp-code mcp-intel mcp-sandbox
```

访问地址：

| 服务                  | 地址                                |
| --------------------- | ----------------------------------- |
| Web                   | http://localhost:3000               |
| platform-app 健康检查 | http://localhost:8080/api/health |
| platform-app MCP 代理 | http://localhost:8080/mcp/mcp-code  |
| OpenObserve           | http://localhost:5080               |
| RabbitMQ 管理台       | http://localhost:15672              |
| PostgreSQL            | localhost:5432                      |
| Redis                 | localhost:6379                      |
| RabbitMQ              | localhost:5672                      |

OpenObserve 登录账号密码取自 `infra/secrets/openobserve.env` 的 `ZO_ROOT_USER_EMAIL` 与 `ZO_ROOT_USER_PASSWORD`；日志 stream 实际名为 `wcow_logs`，字段名被归一为小写（`traceid`、`step`、`timestamp`）。

验证与停止（可选）：

```bash
uv run --package wcow-repo-tools wcow-tools smoke-compose
docker compose --env-file infra/compose/.env-dev -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.dev.yml down -v
```

dev 日志数据保存在 `D:\project\wcow\logs`（下含 `vector` 与 `openobserve` 两个子目录，由 `.env-dev` 的 `WCOW_LOG_DIR` 决定）；dev 中间件数据保存在 `E:\software\wcow`（`postgres`、`redis`、`rabbitmq` 三个子目录），`down -v` 不影响该目录。

#### test 环境（不发布中间件端口，项目名 `wcow-test`，镜像 tag `:test`）

test 环境的 `infra/secrets/openobserve.env` 同样不入库：可手动按上文生成，或直接执行 `scripts/ci-local.sh --compose` / `scripts/ci-local.ps1 -Compose`，脚本会在文件缺失时自动生成（已存在时不覆盖）。test 冒烟结束后会清理 `logs/` 目录。

启动（一行命令）：

```bash
docker compose --env-file infra/compose/.env-test -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.test.yml up -d --build --wait
```

仅重建并重启 5 个业务服务镜像（`web` 与中间件不动）：

```powershell
docker compose --env-file infra/compose/.env-test -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.test.yml up -d --build --wait platform-app orchestrator mcp-code mcp-intel mcp-sandbox
```

验证与停止（可选）：

```bash
uv run --package wcow-repo-tools wcow-tools smoke-compose
docker compose --env-file infra/compose/.env-test -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.test.yml down -v
```

#### prod 环境（仅配置占位，不执行部署）

校验配置：

```bash
docker compose --env-file infra/compose/.env-prod -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.prod.yml config
```

仅重建并重启 5 个业务服务镜像（`web` 与中间件不动，需先填写 `.env-prod` 真实配置）：

```powershell
docker compose --env-file infra/compose/.env-prod -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.prod.yml up -d --build --wait platform-app orchestrator mcp-code mcp-intel mcp-sandbox
```

### 4.3 方式二：本地逐服务启动（开发调试）

前置准备（仓库根目录）：

```bash
uv sync
pnpm install --frozen-lockfile
cd services/platform-java && ./gradlew spotlessApply test bootJar --max-workers=1 && cd ../..
```

> 若 `uv` 未在 PATH 中，请先把 `uv` 安装目录加入 PATH；Windows 下 Gradle 命令可用 `.\gradlew.bat`。

按以下顺序分别打开终端启动：

1. 启动 `mcp-code`（:9101）

```bash
cd services/mcp-code-go
WCOW_MCP_CODE_ADDR=127.0.0.1:9101 go run ./cmd/mcp-code
```

2. 启动 `mcp-intel`（:9102）

```bash
uv run --package wcow-mcp-intel python -m wcow_mcp_intel
```

3. 启动 `mcp-sandbox`（:9103）

```bash
cd services/mcp-sandbox-rust
WCOW_MCP_SANDBOX_ADDR=127.0.0.1:9103 cargo run
```

4. 启动 `platform-app`（:8080，上游指向本机，同时提供健康检查与 MCP 代理）

```bash
cd services/platform-java
java -jar build/libs/platform-app.jar \
  --wcow.gateway.upstreams.mcp-code=http://127.0.0.1:9101/mcp \
  --wcow.gateway.upstreams.mcp-intel=http://127.0.0.1:9102/mcp \
  --wcow.gateway.upstreams.mcp-sandbox=http://127.0.0.1:9103/mcp
```

5. 启动 `orchestrator`（:8000）

```bash
uv run --package wcow-orchestrator python -m wcow_orchestrator
```

6. 启动 `web`（:3000）

```bash
pnpm --filter wcow-web build
pnpm --filter wcow-web start
```

7. 冒烟验证（新终端，仓库根目录）

```bash
uv run --package wcow-repo-tools wcow-tools smoke-compose
```

验证内容：经 `platform-app:8080` 调用三个 MCP 服务的 `tools/list` 分别返回 6 / 3 / 2 个工具；调用 `read_file` 返回 `NOT_IMPLEMENTED`；`platform-app` 健康检查 200；Web 首页含 6 个事件节点。

## 5. 测试与门禁命令

```bash
# 契约与工具链
uv run --package wcow-repo-tools pytest tools/repo-tools/tests
uv run --package wcow-repo-tools wcow-tools check-contracts
uv run --package wcow-repo-tools wcow-tools generate-stubs --check
uv run --package wcow-repo-tools wcow-tools test-hygiene

# Java
cd services/platform-java && ./gradlew spotlessCheck test --max-workers=1

# Python
uv run --package wcow-orchestrator ruff check services/orchestrator-python
uv run --package wcow-orchestrator mypy services/orchestrator-python/src
uv run --package wcow-orchestrator pytest services/orchestrator-python/tests
uv run --package wcow-mcp-intel ruff check services/mcp-intel-python
uv run --package wcow-mcp-intel mypy services/mcp-intel-python/src
uv run --package wcow-mcp-intel pytest services/mcp-intel-python/tests

# Go
cd services/mcp-code-go && test -z "$(gofmt -l .)" && go vet ./... && go test ./...

# Rust
cd services/mcp-sandbox-rust && cargo fmt --check && cargo clippy --all-targets -- -D warnings && cargo test

# Web
pnpm --filter wcow-web lint
pnpm --filter wcow-web typecheck
pnpm --filter wcow-web test
pnpm --filter wcow-web build
```

## 6. CI/CD 说明

### 6.1 GitHub Actions 流水线

工作流文件：[.github/workflows/ci.yml](.github/workflows/ci.yml)

触发方式：

- `push` 到 `main` 分支（校验 + 构建推送镜像）
- `push` 到 `dev` 分支（仅校验，不推送镜像）
- 任意 `pull_request`

共 9 个 job：

| job             | 内容                                                                             |
| --------------- | -------------------------------------------------------------------------------- |
| `contracts`     | `uv sync --frozen`、repo-tools 测试、`check-contracts`、`generate-stubs --check` |
| `hygiene`       | `wcow-tools test-hygiene`                                                        |
| `java`          | Java 25 + Gradle 缓存，`spotlessCheck test --max-workers=1`                      |
| `python`        | orchestrator 与 mcp-intel 的 ruff、mypy、pytest                                  |
| `go`            | gofmt 检查、golangci-lint、go test                                               |
| `rust`          | cargo fmt --check、clippy `-D warnings`、cargo test                              |
| `web`           | pnpm lint、typecheck、test、build                                                |
| `compose-smoke` | 生成凭据、Compose 启动等待健康、`smoke-compose`、`down -v`、`sudo rm -rf logs`  |
| `images`        | 仅 `main` 分支，构建并推送 `ghcr.io/wcow/<service>` 镜像，无部署步骤             |

### 6.2 本地模拟 CI 启动脚本

仓库提供本地 CI 脚本，按 CI 相同顺序执行全部门禁：

```bash
bash scripts/ci-local.sh
```

带 Compose 冒烟：

```bash
bash scripts/ci-local.sh --compose
```

Windows PowerShell：

```powershell
powershell -ExecutionPolicy Bypass -File scripts/ci-local.ps1
powershell -ExecutionPolicy Bypass -File scripts/ci-local.ps1 -Compose
```

本地脚本与 CI 的差异：本地无缓存、不推送镜像；Compose 段在 `infra/secrets/openobserve.env` 缺失时自动生成凭据（已存在时不覆盖），本地日志目录由 `.env-test` 的 `WCOW_LOG_DIR=../../logs` 决定且脚本不主动删除。

### 6.3 本地 CI 脚本阶段说明

脚本正文以 `scripts/ci-local.sh` 与 `scripts/ci-local.ps1` 为准，此处只列阶段目的：

| 阶段 | 内容 | 前置条件 |
| --- | --- | --- |
| `[1/7]` 契约与工具链 | `uv sync --frozen`、repo-tools 测试、`check-contracts`、`generate-stubs --check`、`test-hygiene` | uv 可用 |
| `[2/7]` Java | `spotlessCheck test --max-workers=1` | JDK 25 可用 |
| `[3/7]` Python | orchestrator 与 mcp-intel 的 ruff、mypy、pytest | 已执行 `uv sync` |
| `[4/7]` Go | gofmt 检查、`go vet`、`go test` | Go 1.25 可用 |
| `[5/7]` Rust | `cargo fmt --check`、`cargo clippy -D warnings`、`cargo test` | Rust 工具链可用 |
| `[6/7]` Web | `pnpm install --frozen-lockfile`、lint、typecheck、test、build | Node 24 与 pnpm 10 可用 |
| `[7/7]` Compose 冒烟 | 生成凭据（缺失时）、`up -d --build --wait`、`smoke-compose`、`down -v` | 传入 `--compose` / `-Compose`，Docker 可用 |

### 6.4 发布镜像（仅 main 分支）

`images` job 使用矩阵构建 6 个镜像并推送：

```text
ghcr.io/wcow/platform-app:<git-sha>
ghcr.io/wcow/orchestrator:<git-sha>
ghcr.io/wcow/mcp-code:<git-sha>
ghcr.io/wcow/mcp-intel:<git-sha>
ghcr.io/wcow/mcp-sandbox:<git-sha>
ghcr.io/wcow/web:<git-sha>
```

生产环境占位通过 `WCOW_IMAGE_TAG` 指定镜像版本，CI 不包含任何部署步骤。

## 7. 常见问题

- **MCP 服务为什么宿主机访问不到？** 按架构约束，MCP 三服务只加入 `wcow-internal` 网络且不发布端口，必须通过 `platform-app:8080/mcp/{service}` 访问。
- **为什么业务接口返回 404？** S1 只实现 `/api/health`，其余业务路径只在 OpenAPI 中声明，尚未实现。
- **为什么 MCP 工具调用返回 `NOT_IMPLEMENTED`？** 三个 MCP 服务当前都是 stub，统一返回未实现错误。
- **契约改动后怎么同步？** 修改 `contracts/mcp/tools/*.json` 后执行 `uv run --package wcow-repo-tools wcow-tools generate-stubs`，再运行 `generate-stubs --check`。
- **dev 启动报缺少 `infra/secrets/openobserve.env`？** 按 4.2 dev 小节的前置步骤先生成凭据文件。
- **日志在哪看？** 主路径为 OpenObserve（`http://localhost:5080`，stream `wcow_logs`），`docker compose logs` 仅作兜底；详细说明见 `docs/logging-spec.md`。
