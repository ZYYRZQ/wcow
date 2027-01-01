# scripts 与 CI 工作流模块文档

> 对应代码目录：`scripts/`、`.github/workflows/`、`.githooks/`
> 最后核对日期：2026-12-30

## 1. 模块定位与职责边界

本模块负责本地模拟 CI 门禁脚本、GitHub Actions 流水线定义与推送前 CI 监测钩子。

- 负责：本地按 CI 顺序执行七阶段门禁（可选 Compose 冒烟）、远程 CI 的 9 个 job 定义与镜像推送、`pre-push` 后台启动 `ci-watch`。
- 不负责：各语言门禁的具体命令实现（在服务与 `repo-tools` 中）、部署流程（CI 无部署步骤）。
- 边界：本地脚本与远程 CI 共享同一组门禁命令，但本地无缓存、不推送镜像。

## 2. 目录结构

```text
scripts/
├── ci-local.sh                          # 本地模拟 CI（bash）：[1/7]~[7/7]，--compose 追加 Compose 冒烟
└── ci-local.ps1                         # 本地模拟 CI（PowerShell）：-Compose 追加 Compose 冒烟
.github/workflows/
└── ci.yml                               # GitHub Actions 工作流：9 个 job
.githooks/
├── pre-commit                           # 契约暂存时校验 Apifox 同步状态
└── pre-push                             # 推送后后台执行 wcow-tools ci-watch
```

## 3. 关键入口与处理流程

- `scripts/ci-local.sh`：`set -euo pipefail`，定位仓库根目录后顺序执行：
  1. `[1/7]` 契约与工具链：`uv sync --frozen`、repo-tools 测试、`check-contracts`、`generate-stubs --check`、`test-hygiene`
  2. `[2/7]` Java：`./gradlew spotlessCheck test --max-workers=1`
  3. `[3/7]` Python：orchestrator 与 mcp-intel 的 ruff、mypy、pytest
  4. `[4/7]` Go：`gofmt` 检查、`go vet`、`go test`
  5. `[5/7]` Rust：`cargo fmt --check`、`cargo clippy --all-targets -- -D warnings`、`cargo test`
  6. `[6/7]` Web：`pnpm install --frozen-lockfile`、lint、typecheck、test、build
  7. `[7/7]`（仅 `--compose`）Compose 冒烟：缺失时生成 `infra/secrets/openobserve.env`，`up -d --build --wait`，扫描 6 个业务服务启动日志零警告，`smoke-compose`，`down -v`
- `scripts/ci-local.ps1`：等价逻辑，`$ErrorActionPreference = "Stop"` + `Invoke-Checked` 检查退出码；Compose 段在 `try/finally` 中执行 `down -v`；凭据缺失时用 `[guid]::NewGuid().ToString('N')` 拼接 `Aa1!` 生成密码写入 `infra/secrets/openobserve.env`（已存在不覆盖）。
- `.github/workflows/ci.yml`：触发条件为 `push` 到 `main`/`dev` 与任意 `pull_request`；9 个 job 见第 6 节；`images` job 仅在 `main` 分支执行，依赖前 7 个校验 job 全部通过。
- `.githooks/pre-commit`：暂存区包含 `contracts/http/openapi.yaml` 时执行 `wcow-tools apifox check`，存在差异或校验失败时拦截提交并提示先执行 `apifox sync`。
- `.githooks/pre-push`：校验标准输出/标准错误是否为交互终端（或环境变量 `WCOW_MANUAL_PUSH=1`），非交互环境拒绝推送；通过后读取推送引用与 `local_sha`（删除分支跳过），在仓库根目录后台 `nohup uv run --package wcow-repo-tools wcow-tools ci-watch --sha <sha> >> temp/ci/pre-push.log 2>&1 &`，不阻塞 push 返回。

## 4. 配置项与环境变量

| 名称 | 默认值 | 作用 | 来源文件 |
| --- | --- | --- | --- |
| `--compose`（bash） / `-Compose`（PowerShell） | 未传入 | 追加第 7 段 Compose 冒烟 | `scripts/ci-local.sh`、`scripts/ci-local.ps1` |
| `WCOW_GH_*` | 见 `docs/engineering-spec.md` | `ci-watch` 的 GitHub App 配置 | `infra/compose/.env-dev` |
| `GITHUB_TOKEN` | Actions 注入 | `images` job 登录 GHCR | `.github/workflows/ci.yml` |
| `core.hooksPath` | 未设置 | 启用 `.githooks/pre-push`：`git config core.hooksPath .githooks` | `.githooks/pre-push` |
| `WCOW_MANUAL_PUSH` | 未设置 | 设为 `1` 时强制放行推送（用于非交互终端手动推送），否则仅在交互终端放行 | `.githooks/pre-push` |

## 5. 依赖关系

- 本地脚本依赖：`uv`、JDK 25、Go 1.25、Rust 工具链、Node 24 与 pnpm 10；Compose 段额外依赖 Docker 与 `openssl`（bash 生成随机密码）。
- 远程 CI 依赖：`actions/checkout@v7.0.1`、`astral-sh/setup-uv@v10.4.2`、`actions/setup-java@v6.3.0`、`gradle/actions/setup-gradle@v5.0.2`、`actions/setup-go@v7.1.0`、`golangci/golangci-lint-action@v10.0.0`（golangci-lint v2.16.0）、`dtolnay/rust-toolchain@1.99.1`、`pnpm/action-setup@v6.1.1`、`actions/setup-node@v7.2.0`、`docker/setup-buildx-action@v4.4.1`、`docker/login-action@v4.8.0`、`docker/build-push-action@v7.4.0`。

## 6. 对外契约与接口

GitHub Actions 9 个 job：

| job | 内容 |
| --- | --- |
| `contracts` | `uv sync --frozen`、repo-tools 测试、`check-contracts`、`generate-stubs --check` |
| `hygiene` | `wcow-tools test-hygiene` |
| `java` | Java 25 + Gradle 缓存，`spotlessCheck test --max-workers=1` |
| `python` | orchestrator 与 mcp-intel 的 ruff、mypy、pytest |
| `go` | `gofmt` 检查、golangci-lint、`go test` |
| `rust` | `cargo fmt --check`、`clippy -D warnings`、`cargo test` |
| `web` | pnpm lint、typecheck、test、build |
| `compose-smoke` | 生成 `infra/secrets/openobserve.env`、Compose `up --build --wait`、扫描 6 个业务服务启动日志零警告、`smoke-compose`、`down -v`、`sudo rm -rf logs` |
| `images` | 仅 `main` 分支，矩阵构建并推送 6 个镜像 `ghcr.io/wcow/<service>:<git-sha>` |

- 本地与远程差异：本地无缓存、不推送镜像；Compose 段凭据生成逻辑一致（缺失时生成、已存在不覆盖）；CI 结束后额外 `sudo rm -rf logs`，本地日志目录由 `.env-test` 的 `WCOW_LOG_DIR=../../logs` 决定且脚本不主动删除。
- 镜像推送仅 `main` 分支，无部署步骤。

## 7. 日志与错误处理

- 本地脚本任一门禁失败立即终止（bash `set -euo pipefail`、PowerShell `Invoke-Checked` 抛异常）；PowerShell 的 Compose 段在 `finally` 中保留 `down -v`。
- `pre-push` 钩子输出写入 `temp/ci/pre-push.log`，`ci-watch` 摘要写入 `temp/ci/<run_id>/`。
- 凭据生成失败（目录无权限等）会使脚本终止，需先检查 `infra/secrets/` 权限。

## 8. 测试与门禁

- 脚本语法检查：PowerShell 使用 `[System.Management.Automation.Language.Parser]::ParseFile` 校验；bash 需在类 Unix 环境执行 `bash -n scripts/ci-local.sh`。
- 完整本地门禁：

```bash
bash scripts/ci-local.sh
bash scripts/ci-local.sh --compose
powershell -ExecutionPolicy Bypass -File scripts/ci-local.ps1
powershell -ExecutionPolicy Bypass -File scripts/ci-local.ps1 -Compose
```

## 9. 变更注意事项

- 修改本地脚本阶段时需同步更新 README 6.3 的阶段说明；README 不再内嵌完整脚本正文，避免双份内容漂移。
- 新增门禁命令需同时更新 `ci.yml`、`ci-local.sh`、`ci-local.ps1` 与 `docs/engineering-spec.md` 第 4 节。
- `compose-smoke` 的 `down -v` 与 `sudo rm -rf logs` 必须保持 `if: always()`，避免失败后残留容器与测试日志。
- 依赖版本一律固定，禁止 `latest`。
- `pre-push` 钩子仅在显式执行 `git config core.hooksPath .githooks` 后生效。

## 10. 关联文档

- [AGENTS.md](../../AGENTS.md)
- [docs/engineering-spec.md](../engineering-spec.md)
- [docs/test-maintenance-spec.md](../test-maintenance-spec.md)
- [docs/acceptance-spec.md](../acceptance-spec.md)
