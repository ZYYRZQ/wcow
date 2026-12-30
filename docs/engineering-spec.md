# 工程与环境规范

## 1. 环境职责

| 环境 | 用途 | 中间件端口 | 镜像来源 |
| --- | --- | --- | --- |
| dev | 本地开发调试 | 发布 postgres、redis、rabbitmq 端口 | 本地构建 |
| test | Compose 冒烟与验收 | 不发布 | 本地构建，tag `:test` |
| prod | 配置占位 | 不发布 | `ghcr.io/wcow/<service>:${WCOW_IMAGE_TAG}` |

## 2. Compose 启动

- base：`infra/compose/docker-compose.yml`，项目名 `wcow`（容器名形如 `wcow-web-1`，test 环境由覆盖文件改为 `wcow-test`），10 个容器：`postgres`、`redis`、`rabbitmq`、`platform-app`、`platform-gateway`、`orchestrator`、`mcp-code`、`mcp-intel`、`mcp-sandbox`、`web`。
- 网络：`wcow-edge`（web、platform-app、platform-gateway）与 `wcow-internal`（platform-app、platform-gateway、orchestrator、mcp-code、mcp-intel、mcp-sandbox、postgres、redis、rabbitmq）。
- 仅发布 `web:3000`、`platform-app:8080`、`platform-gateway:8081`；mcp 三服务无 `ports`。
- 全部服务配置 healthcheck，`depends_on` 使用 `condition: service_healthy`。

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

- 环境变量文件与 compose 同目录：`infra/compose/.env-dev`、`infra/compose/.env-test`、`infra/compose/.env-prod`，启动时通过 `--env-file` 指定。
- `.env-dev`、`.env-test` 填写本地默认值；`.env-prod` 仅占位，真实密钥不得提交仓库；本地临时覆盖文件 `.env` / `.env.*` 不入库。

## 4. CI 任务与门禁

| job | 内容 |
| --- | --- |
| `contracts` | uv sync、pytest、`check-contracts`、`generate-stubs --check` |
| `hygiene` | `wcow-tools test-hygiene` |
| `java` | setup-java 25，`./gradlew spotlessCheck test --max-workers=1` |
| `python` | orchestrator 与 mcp-intel 的 ruff、mypy、pytest |
| `go` | gofmt 检查、golangci-lint、go test |
| `rust` | cargo fmt --check、clippy -D warnings、cargo test |
| `web` | pnpm lint、typecheck、test、build |
| `compose-smoke` | compose up --build --wait、smoke-compose、down -v |
| `images` | 仅 main 分支，构建并推送 ghcr 镜像，无部署步骤 |

## 5. 镜像构建推送规则

- 仅 `main` 分支执行 `images` job；使用 `docker/build-push-action` 推送 `ghcr.io/wcow/<service>:<tag>`。
- 不包含任何部署步骤。
- 服务 Dockerfile 均为多阶段构建，运行镜像仅含运行必需内容。

## 6. 日志输出

- 所有服务日志输出 stdout，由容器运行时收集。
- Java 使用 Spring Boot 默认日志；Go 使用 `log/slog`；Python 使用 uvicorn 与 FastMCP 默认输出；Rust 使用 `tracing` 或 `println!` 输出到 stdout。

## 7. CI 监测与本地密钥

- `wcow-tools ci-watch --sha <sha>` 通过 GitHub App 认证跟踪提交对应的 Actions 运行，配置项 `WCOW_GH_*` 放在 `infra/compose/.env-dev`，进程环境变量优先。
- 密钥统一放 `infra/secrets/`，目录入库（`.gitkeep`），目录内密钥文件不入库且加入 `.dockerignore`；读取时校验路径必须位于 `infra/secrets/`。
- 监测输出只写入 `temp/ci/<run_id>/`（`summary.json`、`summary.md`、失败 job 日志），程序只写不读；`temp/` 仅存放一次性内容。
- 推送触发由 `.githooks/pre-push` 后台启动 watcher，启用方式：`git config core.hooksPath .githooks`。
