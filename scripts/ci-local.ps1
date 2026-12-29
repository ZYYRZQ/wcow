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
