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
