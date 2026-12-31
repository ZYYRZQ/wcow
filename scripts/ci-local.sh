#!/usr/bin/env bash
# 本地模拟 CI 脚本：按 CI 顺序执行全部门禁，传入 --compose 时追加 Compose 冒烟
set -euo pipefail

# 定位仓库根目录并切换过去，保证所有命令路径一致
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
WITH_COMPOSE="${1:-}"

# [1/7] 契约与工具链：同步锁文件依赖，跑仓库工具单测、契约校验、存根一致性与测试卫生
# 前置条件：uv 可用；任一命令非 0 退出码立即终止后续阶段（set -euo pipefail）
echo "[1/7] 契约与工具链"
uv sync --frozen
uv run --package wcow-repo-tools pytest -W error tools/repo-tools/tests
uv run --package wcow-repo-tools wcow-tools check-contracts
uv run --package wcow-repo-tools wcow-tools generate-stubs --check
uv run --package wcow-repo-tools wcow-tools test-hygiene

# [2/7] Java：Spotless 格式校验 + 全模块单元测试
# 前置条件：JDK 25 可用；失败时 gradlew 非 0 退出即终止
echo "[2/7] Java"
(cd services/platform-java && chmod +x gradlew && ./gradlew spotlessCheck test --max-workers=1)

# [3/7] Python：编排服务与情报 MCP 各自执行 ruff、mypy、pytest
# 前置条件：已执行 uv sync；失败时对应命令非 0 退出即终止
echo "[3/7] Python"
uv run --package wcow-orchestrator ruff check services/orchestrator-python
uv run --package wcow-orchestrator mypy services/orchestrator-python/src
uv run --package wcow-orchestrator pytest -W error services/orchestrator-python/tests
uv run --package wcow-mcp-intel ruff check services/mcp-intel-python
uv run --package wcow-mcp-intel mypy services/mcp-intel-python/src
uv run --package wcow-mcp-intel pytest -W error services/mcp-intel-python/tests

# [4/7] Go：gofmt 检查、go vet 与 go test
# 前置条件：Go 1.25 可用；gofmt 有输出或任一命令失败即终止
echo "[4/7] Go"
(cd services/mcp-code-go && test -z "$(gofmt -l .)" && go vet ./... && go test ./...)

# [5/7] Rust：rustfmt 检查、clippy 告警视为错误、cargo test
# 前置条件：Rust 工具链可用；失败时对应命令非 0 退出即终止
echo "[5/7] Rust"
(cd services/mcp-sandbox-rust && cargo fmt --check && cargo clippy --all-targets -- -D warnings && cargo test)

# [6/7] Web：按锁文件安装依赖，执行 lint、类型检查、测试与生产构建
# 前置条件：Node 24 与 pnpm 10 可用；失败时对应命令非 0 退出即终止
echo "[6/7] Web"
pnpm install --frozen-lockfile
pnpm --filter wcow-web lint
pnpm --filter wcow-web typecheck
pnpm --filter wcow-web test
pnpm --filter wcow-web build

# 可选第 7 段：使用 test 环境变量文件启动整套 Compose 并执行冒烟
# 本地与 CI 差异：CI 的 compose-smoke job 会自动生成 infra/secrets/openobserve.env 并在结束后 sudo rm -rf logs；
# 本地脚本同样在凭据缺失时生成，但日志目录由 .env-test 的 WCOW_LOG_DIR 决定，脚本不主动删除
if [ "$WITH_COMPOSE" = "--compose" ]; then
  echo "[7/7] Compose 冒烟"
  # 凭据文件不入库；仅缺失时生成，已存在时不覆盖，避免重置本地 OpenObserve 登录密码
  if [ ! -f infra/secrets/openobserve.env ]; then
    mkdir -p infra/secrets
    printf 'ZO_ROOT_USER_EMAIL=root@wcow.local\nZO_ROOT_USER_PASSWORD=%sAa1!\n' "$(openssl rand -hex 16)" > infra/secrets/openobserve.env
  fi
  # JWT 双密钥文件不入库；仅缺失时生成，已存在时不覆盖，避免重置本地会话
  if [ ! -f infra/secrets/jwt.env ]; then
    mkdir -p infra/secrets
    printf 'JWT_ACCESS_SECRET=%s\nJWT_REFRESH_SECRET=%s\n' "$(openssl rand -base64 48)" "$(openssl rand -base64 48)" > infra/secrets/jwt.env
  fi
  # 前置条件：Docker 可用；--wait 会等待全部服务健康检查通过
  docker compose --env-file infra/compose/.env-test -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.test.yml up -d --build --wait
  # 扫描 6 个业务服务启动日志，出现 WARN、Warning、DeprecationWarning 即失败
  docker compose --env-file infra/compose/.env-test -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.test.yml logs --no-color platform-app orchestrator mcp-code mcp-intel mcp-sandbox web > "${TMPDIR:-/tmp}/compose-startup.log"
  if grep -nE "WARN|Warning|DeprecationWarning" "${TMPDIR:-/tmp}/compose-startup.log"; then exit 1; fi
  uv run --package wcow-repo-tools wcow-tools smoke-compose
  docker compose --env-file infra/compose/.env-test -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.test.yml down -v
fi

echo "全部检查通过"
