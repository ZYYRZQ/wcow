# wcow

## 1. 项目简介

`wcow` 是面向 AI 辅助研发的多语言 Monorepo，S1 阶段完成契约冻结与工程基建，包含：

- 四组冻结契约：统一错误、MCP 工具、事件流、HTTP OpenAPI。
- 六个可启动服务骨架：`platform-app`、`platform-gateway`、`orchestrator`、`mcp-code`、`mcp-intel`、`mcp-sandbox`。
- Next.js 前端：用模拟事件渲染六类事件。
- 工具链 `wcow-tools`：契约校验、四语言 stub 生成、测试卫生扫描、Compose 冒烟。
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
| 测试            | JUnit 5 + ArchUnit、pytest、go test、cargo test、Vitest + Testing Library + ajv |

## 3. 目录结构

```text
wcow/
├── AGENTS.md                    # 开发规范总入口
├── README.md                    # 项目介绍与启动/CI 脚本
├── docs/                        # SDD 规范文档
├── contracts/                   # 四组冻结契约
│   ├── common/                  # 统一错误 schema 与样例
│   ├── mcp/                     # 工具元 schema 与 12 个工具描述符
│   ├── events/                  # 事件信封、六类载荷、AsyncAPI
│   └── http/                    # OpenAPI 3.1
├── tools/repo-tools/            # wcow-tools 工具链
├── services/
│   ├── platform-java/           # platform-common / platform-app / platform-gateway
│   ├── mcp-code-go/             # :9101
│   ├── mcp-intel-python/        # :9102
│   ├── mcp-sandbox-rust/        # :9103
│   ├── orchestrator-python/     # :8000
│   └── web/                     # :3000
├── infra/compose/               # base / dev / test / prod 编排与 .env-dev / .env-test / .env-prod
├── scripts/                     # 本地 CI 脚本
└── .github/workflows/ci.yml     # GitHub Actions CI/CD
```

## 4. 启动顺序

### 4.1 依赖关系

启动顺序由健康检查依赖决定：

```text
postgres / redis / rabbitmq
        ↓
mcp-code :9101  ─┐
mcp-intel :9102 ─┼─→ platform-gateway :8081 ─→ orchestrator :8000
mcp-sandbox :9103┘
platform-app :8080 ─→ web :3000
```

1. 中间件：`postgres`、`redis`、`rabbitmq`
2. MCP 三服务：`mcp-code`、`mcp-intel`、`mcp-sandbox`
3. 网关：`platform-gateway`
4. 平台主服务：`platform-app`
5. 编排服务：`orchestrator`
6. 前端：`web`
7. 冒烟验证：`wcow-tools smoke-compose`

### 4.2 方式一：Docker Compose 一键启动（推荐）

环境变量文件与 compose 文件放在同一目录 `infra/compose/`，按环境区分：

| 文件                      | 环境 | 说明                                                 |
| ------------------------- | ---- | ---------------------------------------------------- |
| `infra/compose/.env-dev`  | dev  | 已填本地默认值，启动时用 `--env-file` 加载           |
| `infra/compose/.env-test` | test | 已填测试默认值，启动时用 `--env-file` 加载           |
| `infra/compose/.env-prod` | prod | 生产占位，部署前逐项填写真实值，真实密钥不得提交仓库 |

#### dev 环境（发布中间件端口，项目名 `wcow`，便于本地调试）

启动（一行命令）：

```bash
docker compose --env-file infra/compose/.env-dev -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.dev.yml up -d --build --wait
```

访问地址：

| 服务                  | 地址                                |
| --------------------- | ----------------------------------- |
| Web                   | http://localhost:3000               |
| platform-app 健康检查 | http://localhost:8080/api/v1/health |
| platform-gateway      | http://localhost:8081/mcp/mcp-code  |
| RabbitMQ 管理台       | http://localhost:15672              |
| PostgreSQL            | localhost:5432                      |
| Redis                 | localhost:6379                      |
| RabbitMQ              | localhost:5672                      |

验证与停止（可选）：

```bash
uv run --package wcow-repo-tools wcow-tools smoke-compose
docker compose --env-file infra/compose/.env-dev -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.dev.yml down -v
```

dev 中间件数据保存在 `E:\software\wcow`（`postgres`、`redis`、`rabbitmq` 三个子目录），`down -v` 不影响该目录。

#### test 环境（不发布中间件端口，项目名 `wcow-test`，镜像 tag `:test`）

启动（一行命令）：

```bash
docker compose --env-file infra/compose/.env-test -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.test.yml up -d --build --wait
```

验证与停止（可选）：

```bash
uv run --package wcow-repo-tools wcow-tools smoke-compose
docker compose --env-file infra/compose/.env-test -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.test.yml down -v
```

#### prod 环境（仅配置占位，不执行部署）

```bash
docker compose --env-file infra/compose/.env-prod -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.prod.yml config
```

### 4.3 方式二：本地逐服务启动（开发调试）

前置准备（仓库根目录）：

```bash
uv sync
pnpm install --frozen-lockfile
cd services/platform-java && ./gradlew spotlessApply test :platform-app:bootJar :platform-gateway:bootJar --max-workers=1 && cd ../..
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

4. 启动 `platform-gateway`（:8081，上游指向本机）

```bash
cd services/platform-java
java -jar platform-gateway/build/libs/platform-gateway-0.1.0.jar \
  --wcow.gateway.upstreams.mcp-code=http://127.0.0.1:9101/mcp \
  --wcow.gateway.upstreams.mcp-intel=http://127.0.0.1:9102/mcp \
  --wcow.gateway.upstreams.mcp-sandbox=http://127.0.0.1:9103/mcp
```

5. 启动 `platform-app`（:8080）

```bash
cd services/platform-java
java -jar platform-app/build/libs/platform-app-0.1.0.jar
```

6. 启动 `orchestrator`（:8000）

```bash
uv run --package wcow-orchestrator python -m wcow_orchestrator
```

7. 启动 `web`（:3000）

```bash
pnpm --filter wcow-web build
pnpm --filter wcow-web start
```

8. 冒烟验证（新终端，仓库根目录）

```bash
uv run --package wcow-repo-tools wcow-tools smoke-compose
```

验证内容：经网关调用三个 MCP 服务的 `tools/list` 分别返回 6 / 3 / 2 个工具；调用 `read_file` 返回 `NOT_IMPLEMENTED`；`platform-app` 健康检查 200；Web 首页含 6 个事件节点。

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
cd services/mcp-code-go && gofmt -l . && go vet ./... && go test ./...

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

- `push` 到 `main` 分支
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
| `compose-smoke` | Compose 启动等待健康、`smoke-compose`、`down -v`                                 |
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

### 6.3 CI/CD 启动脚本内容

`scripts/ci-local.sh`：

```bash
#!/usr/bin/env bash
# 本地模拟 CI 脚本：按 CI 顺序执行全部门禁，传入 --compose 时追加 Compose 冒烟
set -euo pipefail

# 定位仓库根目录并切换过去，保证所有命令路径一致
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
WITH_COMPOSE="${1:-}"

echo "[1/7] 契约与工具链"
uv sync --frozen
uv run --package wcow-repo-tools pytest tools/repo-tools/tests
uv run --package wcow-repo-tools wcow-tools check-contracts
uv run --package wcow-repo-tools wcow-tools generate-stubs --check
uv run --package wcow-repo-tools wcow-tools test-hygiene

echo "[2/7] Java"
(cd services/platform-java && chmod +x gradlew && ./gradlew spotlessCheck test --max-workers=1)

echo "[3/7] Python"
uv run --package wcow-orchestrator ruff check services/orchestrator-python
uv run --package wcow-orchestrator mypy services/orchestrator-python/src
uv run --package wcow-orchestrator pytest services/orchestrator-python/tests
uv run --package wcow-mcp-intel ruff check services/mcp-intel-python
uv run --package wcow-mcp-intel mypy services/mcp-intel-python/src
uv run --package wcow-mcp-intel pytest services/mcp-intel-python/tests

echo "[4/7] Go"
(cd services/mcp-code-go && test -z "$(gofmt -l .)" && go vet ./... && go test ./...)

echo "[5/7] Rust"
(cd services/mcp-sandbox-rust && cargo fmt --check && cargo clippy --all-targets -- -D warnings && cargo test)

echo "[6/7] Web"
pnpm install --frozen-lockfile
pnpm --filter wcow-web lint
pnpm --filter wcow-web typecheck
pnpm --filter wcow-web test
pnpm --filter wcow-web build

# 可选第 7 段：使用 test 环境变量文件启动整套 Compose 并执行冒烟
if [ "$WITH_COMPOSE" = "--compose" ]; then
  echo "[7/7] Compose 冒烟"
  docker compose --env-file infra/compose/.env-test -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.test.yml up -d --build --wait
  uv run --package wcow-repo-tools wcow-tools smoke-compose
  docker compose --env-file infra/compose/.env-test -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.test.yml down -v
fi

echo "全部检查通过"
```

`scripts/ci-local.ps1`：

```powershell
# 本地模拟 CI 脚本：按 CI 顺序执行全部门禁，传入 -Compose 时追加 Compose 冒烟
param([switch]$Compose)

$ErrorActionPreference = "Stop"
# 定位仓库根目录并切换过去，保证所有命令路径一致
$Root = Split-Path -Parent $PSScriptRoot
Set-Location $Root

# 执行命令并检查退出码，非 0 时抛出异常终止后续步骤
function Invoke-Checked {
    param([scriptblock]$Action)
    & $Action
    if ($LASTEXITCODE -ne 0) {
        throw "命令执行失败，退出码 $LASTEXITCODE"
    }
}

Write-Host "[1/7] 契约与工具链"
Invoke-Checked { uv sync --frozen }
Invoke-Checked { uv run --package wcow-repo-tools pytest tools/repo-tools/tests }
Invoke-Checked { uv run --package wcow-repo-tools wcow-tools check-contracts }
Invoke-Checked { uv run --package wcow-repo-tools wcow-tools generate-stubs --check }
Invoke-Checked { uv run --package wcow-repo-tools wcow-tools test-hygiene }

Write-Host "[2/7] Java"
Push-Location services/platform-java
Invoke-Checked { .\gradlew.bat spotlessCheck test --max-workers=1 }
Pop-Location

Write-Host "[3/7] Python"
Invoke-Checked { uv run --package wcow-orchestrator ruff check services/orchestrator-python }
Invoke-Checked { uv run --package wcow-orchestrator mypy services/orchestrator-python/src }
Invoke-Checked { uv run --package wcow-orchestrator pytest services/orchestrator-python/tests }
Invoke-Checked { uv run --package wcow-mcp-intel ruff check services/mcp-intel-python }
Invoke-Checked { uv run --package wcow-mcp-intel mypy services/mcp-intel-python/src }
Invoke-Checked { uv run --package wcow-mcp-intel pytest services/mcp-intel-python/tests }

Write-Host "[4/7] Go"
Push-Location services/mcp-code-go
Invoke-Checked { if (gofmt -l .) { throw "gofmt 检查失败" } }
Invoke-Checked { go vet ./... }
Invoke-Checked { go test ./... }
Pop-Location

Write-Host "[5/7] Rust"
Push-Location services/mcp-sandbox-rust
Invoke-Checked { cargo fmt --check }
Invoke-Checked { cargo clippy --all-targets -- -D warnings }
Invoke-Checked { cargo test }
Pop-Location

Write-Host "[6/7] Web"
Invoke-Checked { pnpm install --frozen-lockfile }
Invoke-Checked { pnpm --filter wcow-web lint }
Invoke-Checked { pnpm --filter wcow-web typecheck }
Invoke-Checked { pnpm --filter wcow-web test }
Invoke-Checked { pnpm --filter wcow-web build }

# 可选第 7 段：使用 test 环境变量文件启动整套 Compose 并执行冒烟
if ($Compose) {
    Write-Host "[7/7] Compose 冒烟"
    try {
        Invoke-Checked { docker compose --env-file infra/compose/.env-test -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.test.yml up -d --build --wait }
        Invoke-Checked { uv run --package wcow-repo-tools wcow-tools smoke-compose }
    }
    finally {
        docker compose --env-file infra/compose/.env-test -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.test.yml down -v
    }
}

Write-Host "全部检查通过"
```

### 6.4 发布镜像（仅 main 分支）

`images` job 使用矩阵构建 7 个镜像并推送：

```text
ghcr.io/wcow/platform-app:<git-sha>
ghcr.io/wcow/platform-gateway:<git-sha>
ghcr.io/wcow/orchestrator:<git-sha>
ghcr.io/wcow/mcp-code:<git-sha>
ghcr.io/wcow/mcp-intel:<git-sha>
ghcr.io/wcow/mcp-sandbox:<git-sha>
ghcr.io/wcow/web:<git-sha>
```

生产环境占位通过 `WCOW_IMAGE_TAG` 指定镜像版本，CI 不包含任何部署步骤。

## 7. 常见问题

- **MCP 服务为什么宿主机访问不到？** 按架构约束，MCP 三服务只加入 `wcow-internal` 网络且不发布端口，必须通过 `platform-gateway:8081/mcp/{service}` 访问。
- **为什么业务接口返回 404？** S1 只实现 `/api/v1/health`，其余业务路径只在 OpenAPI 中声明，尚未实现。
- **为什么 MCP 工具调用返回 `NOT_IMPLEMENTED`？** 三个 MCP 服务当前都是 stub，统一返回未实现错误。
- **契约改动后怎么同步？** 修改 `contracts/mcp/tools/*.json` 后执行 `uv run --package wcow-repo-tools wcow-tools generate-stubs`，再运行 `generate-stubs --check`。
