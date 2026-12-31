# 本地模拟 CI 脚本：按 CI 顺序执行全部门禁，传入 -Compose 时追加 Compose 冒烟
param([switch]$Compose)

# 任一命令失败即抛出异常终止后续阶段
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

# [1/7] 契约与工具链：同步锁文件依赖，跑仓库工具单测、契约校验、存根一致性与测试卫生
# 前置条件：uv 可用；失败时 Invoke-Checked 立即抛出异常终止
Write-Host "[1/7] 契约与工具链"
Invoke-Checked { uv sync --frozen }
Invoke-Checked { uv run --package wcow-repo-tools pytest -W error tools/repo-tools/tests }
Invoke-Checked { uv run --package wcow-repo-tools wcow-tools check-contracts }
Invoke-Checked { uv run --package wcow-repo-tools wcow-tools generate-stubs --check }
Invoke-Checked { uv run --package wcow-repo-tools wcow-tools test-hygiene }

# [2/7] Java：Spotless 格式校验 + 全模块单元测试
# 前置条件：JDK 25 可用；失败时 gradlew.bat 非 0 退出即终止
Write-Host "[2/7] Java"
Push-Location services/platform-java
Invoke-Checked { .\gradlew.bat spotlessCheck test --max-workers=1 }
Pop-Location

# [3/7] Python：编排服务与情报 MCP 各自执行 ruff、mypy、pytest
# 前置条件：已执行 uv sync；失败时对应命令非 0 退出即终止
Write-Host "[3/7] Python"
Invoke-Checked { uv run --package wcow-orchestrator ruff check services/orchestrator-python }
Invoke-Checked { uv run --package wcow-orchestrator mypy services/orchestrator-python/src }
Invoke-Checked { uv run --package wcow-orchestrator pytest -W error services/orchestrator-python/tests }
Invoke-Checked { uv run --package wcow-mcp-intel ruff check services/mcp-intel-python }
Invoke-Checked { uv run --package wcow-mcp-intel mypy services/mcp-intel-python/src }
Invoke-Checked { uv run --package wcow-mcp-intel pytest -W error services/mcp-intel-python/tests }

# [4/7] Go：gofmt 检查、go vet 与 go test
# 前置条件：Go 1.25 可用；gofmt 有输出或任一命令失败即终止
Write-Host "[4/7] Go"
Push-Location services/mcp-code-go
Invoke-Checked { if (gofmt -l .) { throw "gofmt 检查失败" } }
Invoke-Checked { go vet ./... }
Invoke-Checked { go test ./... }
Pop-Location

# [5/7] Rust：rustfmt 检查、clippy 告警视为错误、cargo test
# 前置条件：Rust 工具链可用；失败时对应命令非 0 退出即终止
Write-Host "[5/7] Rust"
Push-Location services/mcp-sandbox-rust
Invoke-Checked { cargo fmt --check }
Invoke-Checked { cargo clippy --all-targets -- -D warnings }
Invoke-Checked { cargo test }
Pop-Location

# [6/7] Web：按锁文件安装依赖，执行 lint、类型检查、测试与生产构建
# 前置条件：Node 24 与 pnpm 10 可用；失败时对应命令非 0 退出即终止
Write-Host "[6/7] Web"
Invoke-Checked { pnpm install --frozen-lockfile }
Invoke-Checked { pnpm --filter wcow-web lint }
Invoke-Checked { pnpm --filter wcow-web typecheck }
Invoke-Checked { pnpm --filter wcow-web test }
Invoke-Checked { pnpm --filter wcow-web build }

# 可选第 7 段：使用 test 环境变量文件启动整套 Compose 并执行冒烟
# 本地与 CI 差异：CI 的 compose-smoke job 会自动生成 infra/secrets/openobserve.env 并在结束后 sudo rm -rf logs；
# 本地脚本同样在凭据缺失时生成，但日志目录由 .env-test 的 WCOW_LOG_DIR 决定，脚本不主动删除
if ($Compose) {
    Write-Host "[7/7] Compose 冒烟"
    # 凭据文件不入库；仅缺失时生成，已存在时不覆盖，避免重置本地 OpenObserve 登录密码
    $secretsDir = Join-Path $Root "infra/secrets"
    $credentialFile = Join-Path $secretsDir "openobserve.env"
    if (-not (Test-Path $credentialFile)) {
        New-Item -ItemType Directory -Force -Path $secretsDir | Out-Null
        # 32 位十六进制随机串加固定后缀，保证同时包含大小写字母、数字与符号
        $password = "$([guid]::NewGuid().ToString('N'))Aa1!"
        Set-Content -Path $credentialFile -Value @(
            "ZO_ROOT_USER_EMAIL=root@wcow.local"
            "ZO_ROOT_USER_PASSWORD=$password"
        ) -Encoding ascii
    }
    # JWT 双密钥文件不入库；仅缺失时生成，已存在时不覆盖，避免重置本地会话
    $jwtFile = Join-Path $secretsDir "jwt.env"
    if (-not (Test-Path $jwtFile)) {
        New-Item -ItemType Directory -Force -Path $secretsDir | Out-Null
        # 每套密钥 48 字节随机数做 Base64 编码，满足至少 32 字节强度要求
        $accessBytes = New-Object byte[] 48
        $refreshBytes = New-Object byte[] 48
        [System.Security.Cryptography.RandomNumberGenerator]::Fill($accessBytes)
        [System.Security.Cryptography.RandomNumberGenerator]::Fill($refreshBytes)
        $accessSecret = [Convert]::ToBase64String($accessBytes)
        $refreshSecret = [Convert]::ToBase64String($refreshBytes)
        Set-Content -Path $jwtFile -Value @(
            "JWT_ACCESS_SECRET=$accessSecret"
            "JWT_REFRESH_SECRET=$refreshSecret"
        ) -Encoding ascii
    }
    try {
        # 前置条件：Docker 可用；--wait 会等待全部服务健康检查通过
        Invoke-Checked { docker compose --env-file infra/compose/.env-test -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.test.yml up -d --build --wait }
        # 扫描 6 个业务服务启动日志，出现 WARN、Warning、DeprecationWarning 即失败
        $startupLog = Join-Path $env:TEMP "compose-startup.log"
        docker compose --env-file infra/compose/.env-test -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.test.yml logs --no-color platform-app orchestrator mcp-code mcp-intel mcp-sandbox web > $startupLog
        if ($LASTEXITCODE -ne 0) {
            throw "收集 compose 启动日志失败，退出码 $LASTEXITCODE"
        }
        $hits = Select-String -Path $startupLog -Pattern "WARN|Warning|DeprecationWarning"
        if ($hits) {
            $hits | ForEach-Object { Write-Host $_ }
            throw "compose 启动日志存在警告"
        }
        Invoke-Checked { uv run --package wcow-repo-tools wcow-tools smoke-compose }
    }
    finally {
        # 无论成功失败都清理容器与数据卷
        docker compose --env-file infra/compose/.env-test -f infra/compose/docker-compose.yml -f infra/compose/docker-compose.test.yml down -v
    }
}

Write-Host "全部检查通过"
