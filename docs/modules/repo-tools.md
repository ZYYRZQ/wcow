# tools/repo-tools 模块文档

> 对应代码目录：`tools/repo-tools/`
> 最后核对日期：2026-12-31

## 1. 模块定位与职责边界

`repo-tools` 是仓库级 Python 工具包（包名 `wcow_tools`，命令入口 `wcow-tools`），负责契约校验、四语言工具清单生成、测试卫生扫描、Compose 冒烟、GitHub Actions 监测与 Apifox 接口同步。

- 负责：`check-contracts`、`generate-stubs`（含 `--check`）、`test-hygiene`、`smoke-compose`、`ci-watch`、`apifox add/sync/check` 六个子命令。
- 不负责：业务服务实现、CI 工作流编排（在 `.github/workflows/ci.yml`）。
- 边界：只读取 `contracts/` 与仓库文件，除 `generate-stubs` 写入四份生成文件、`ci-watch` 写入 `temp/ci/` 外不修改业务代码。

## 2. 目录结构

```text
tools/repo-tools/
├── pyproject.toml                      # 包元数据、wcow-tools 入口、ruff 配置
├── src/wcow_tools/
│   ├── __init__.py
│   ├── cli.py                          # argparse 入口与子命令分发
│   ├── contracts.py                    # 契约校验：工具、错误、事件、日志、AsyncAPI、OpenAPI
│   ├── stub_gen.py                     # 工具清单生成与一致性检查（Go/Python/Rust/Java）
│   ├── hygiene.py                      # 五类语言测试卫生扫描（A1/A2/A3/HY1）
│   ├── smoke.py                        # Compose 冒烟检查（MCP 握手、工具数、健康检查、Web 节点）
│   ├── ci_watch.py                     # GitHub Actions 运行跟踪与摘要落盘
│   └── apifox.py                       # OpenAPI 导入、单接口新增与同步差异核查
└── tests/
    ├── test_apifox.py
    ├── test_cli.py
    ├── test_contracts.py
    ├── test_stub_gen.py
    ├── test_hygiene.py
    ├── test_vector_config.py
    └── fixtures/
```

## 3. 关键入口与处理流程

- `cli.py:main`：解析子命令并分发，仓库根目录优先读 `WCOW_REPO_ROOT`（默认当前目录），契约目录优先读 `WCOW_CONTRACTS_DIR`（默认 `<repo>/contracts`）；存在错误或违规时返回退出码 1，错误输出到 stderr。
- `check-contracts` → `contracts.check_contracts`：校验工具契约（schema、文件名与 name 一致、去重、service 合法）、错误示例（schema、retryable 一致、错误码全覆盖）、事件示例（信封 + payload）、日志示例（schema、6 个 service 覆盖、trace/无 trace/error/附加字段四类场景）、AsyncAPI（3.0.0、`events.stream` 频道与六类消息）、OpenAPI（3.1.x、`bearerAuth`、server 地址、operationId/tags/summary、2xx 与 501、RESTful 路径规则、受保护操作必须声明 `Authorization` 请求头参数、`/api/**` 的 4xx/5xx 必须引用 `common/error-message.schema.json` 且 `/api/mcp/**` 必须引用 `common/error.schema.json`、4xx/5xx 错误响应媒体类型仅允许 `application/json`、PATCH 请求体媒体类型必须为 `application/merge-patch+json` 且 2xx 仅允许 `204` 与 `204` 不得声明响应体（`refreshCurrentSession` 例外）、DELETE 2xx 不得声明响应体、POST `201`/`202` 不得声明响应体（仅 `createSession` 与 `createInvitation` 例外）、单资源详情 GET 必须声明 304 与 ETag 响应头、携带 `Idempotency-Key` 的 POST 必须声明 422 响应、`x-apifox-folder` 必填与多级目录格式、401 与 403 固定语义：`Unauthenticated` 与 `LoginExpired` 组件描述固定且引用 `common/error-message.schema.json`，非 `/api/mcp` 操作 401 与 403 必须成对声明且只能引用固定组件，携带 `Authorization` 的操作必须同时声明 401 与 403，未携带 `Authorization` 的操作不得声明 401/403（`refreshCurrentSession` 例外且必须同时声明），`POST /api/sessions` 不得声明 401 或 403）。
- `generate-stubs` → `stub_gen.write_all` / `check_all`：按服务分组渲染并写入 `services/mcp-code-go/internal/contract/tools_gen.go`、`services/mcp-intel-python/src/wcow_mcp_intel/contract/tools_gen.py`、`services/mcp-sandbox-rust/src/contract/tools_gen.rs`、`services/platform-java/src/main/java/com/wcow/platform/gateway/contract/ToolCatalogGen.java`；`--check` 只比较不写盘，内容过期或缺失返回 1。
- `test-hygiene` → `hygiene.scan`：扫描 Java/Python/Go/Rust/TS 测试文件，输出 `Violation(rule, file, symbol)` 并按文件与符号排序。
- `smoke-compose` → `smoke.run`：经 `platform-app:8080` 对 mcp-code/mcp-intel/mcp-sandbox 完成 `initialize` 握手并校验工具数量（6/3/2），调用 mcp-code 的 `read_file` 校验 `isError=true` 且错误体 `code=NOT_IMPLEMENTED`，校验 `platform-app` 健康检查 200 与 Web 首页 6 个 `data-event-type` 节点。
- `ci-watch` → `ci_watch.watch`：读取 `infra/compose/.env-dev` 的 `WCOW_GH_*` 配置与 `infra/secrets/github-app.pem`，签发 RS256 JWT 换取 installation token（仅内存缓存），按 sha 轮询运行结果，拉取 job、annotations 与失败日志写入 `temp/ci/<run_id>/`（`summary.json`、`summary.md`、失败 job 日志）。
- `apifox sync/add/check` → `apifox.sync_openapi` / `add_endpoint` / `check_sync`：读取 `infra/secrets/apifox.json` 或命令行参数中的 token 与 project-id；`sync_openapi` 禁止全量导入 OpenAPI（不再调用 `POST /v1/projects/{project_id}/import-openapi`），而是读取本地操作与 `_list_http_apis` 远端接口按 `(method, path)` 匹配：本地存在而远端缺失的接口经 `POST /api/v1/projects/{project_id}/http-apis` 按单个 operation 的 `summary`、`method`、`path`、`folderId`、`requestBody`、`parameters`、`tags`、`description` 单独创建；两侧都存在的接口经 `_diff_endpoint` 仅计算 `name`（与 `summary` 不一致时）、`requestBody.type`/`mediaType`（仅非 JSON 媒体类型不一致时）、`parameters.header` 中的 `Content-Type` 项（仅新增或替换该一项）、目标前后置脚本项（仅新增、替换或移除）的差异，`description`、`responses`、其他请求头与参数不写入变更集合；无变更时跳过不发送 PUT，有变更时经 `_minimal_endpoint_payload` 深拷贝远端接口仅覆写变更字段后 PUT；同步输出 `counters` 包含 `endpointCreated`、`endpointUpdated`、`endpointSkipped`、`scriptLibraryUpdated`，CLI 随后调用 `check_sync` 输出剩余差异。登录/刷新接口写入令牌提取后置脚本（`wcow-token-extract`），携带 `Authorization` 请求头的受保护接口写入 401 与 403 自动刷新后置脚本（`wcow-token-refresh`），非 `application/json` 请求体补充显式 `Content-Type` 请求头、将 Body 类型改为 `raw` 并同步 `mediaType`，同时写入强制覆盖 `Content-Type` 的前置脚本。脚本库复用规则：每次同步先按本地操作统计脚本使用接口数量，数量 ≥2 时将固定四条脚本（`wcow-token-extract`、`wcow-token-refresh`、`wcow-content-type-form`、`wcow-content-type-merge-patch`）写入或更新脚本库（按名称查询，不存在 POST 创建，内容不同 PUT 更新，内容一致跳过）且接口处理器项改为 `type=commonScript` 引用脚本库条目（`data` 仅存条目 id，不写内联脚本内容），数量 =1 时保持 `type=customScript` 内联写法，数量 =0 时不写入也不删除脚本库已有条目。`add_endpoint` 新增单个接口（支持请求头、请求体、前后置脚本），`check_sync` 通过 `export_openapi` 导出远端文档并与本地契约按 `(method, path)` 对比 `summary`、请求体媒体类型与显式 `Content-Type` 请求头，输出 `missing`、`extra`、`changed`。

## 4. 配置项与环境变量

| 名称 | 默认值 | 作用 | 来源文件 |
| --- | --- | --- | --- |
| `WCOW_REPO_ROOT` | 当前工作目录 | 仓库根目录覆盖 | `cli.py`、`ci_watch.py` |
| `WCOW_CONTRACTS_DIR` | `<repo>/contracts` | 契约根目录覆盖 | `cli.py` |
| `WCOW_GH_APP_ID` | 无 | GitHub App ID（进程环境变量优先于 env 文件） | `ci_watch.py` |
| `WCOW_GH_INSTALLATION_ID` | 空（自动查询） | App 安装 ID | `ci_watch.py` |
| `WCOW_GH_PRIVATE_KEY_FILE` | `infra/secrets/github-app.pem` | 私钥路径，必须位于 `infra/secrets/` 内 | `ci_watch.py` |
| `WCOW_GH_REPO` | `ZYYRZQ/wcow` | 监测仓库 | `ci_watch.py` |
| `WCOW_GH_INTERVAL` / `WCOW_GH_TIMEOUT` | `10` / `1800` | 轮询间隔与超时秒数 | `ci_watch.py` |
| Apifox token / project-id | 无 | 命令行参数 > 环境变量 > `infra/secrets/apifox.json` | `apifox.py` |

## 5. 依赖关系

- 运行时（`pyproject.toml`）：`jsonschema>=4.23`、`pyyaml>=6.0`、`pytest>=8.0`、`ruff>=0.6`、`cryptography>=43.0`。
- 构建后端：`hatchling`，仅打包 `src/wcow_tools`。
- 命令入口：`[project.scripts] wcow-tools = "wcow_tools.cli:main"`。
- 统一经根目录 `uv run --package wcow-repo-tools` 执行。

## 6. 对外契约与接口

- 校验对象：`contracts/common`、`contracts/mcp`、`contracts/events`、`contracts/http` 四组契约。
- 生成文件路径固定（`stub_gen.py` 中 `GO_REL`、`PY_REL`、`RS_REL`、`JAVA_REL`），统一头部 `Code generated by wcow-tools; DO NOT EDIT.`。
- 命令输出：错误写 stderr，`generate-stubs` 成功时 stdout 输出写入文件路径，`apifox sync` 输出 `counters` JSON 与剩余差异 JSON，`apifox check` 输出差异 JSON（无差异退出 0，有差异退出 1）。
- `ci-watch` 输出目录限定在 `temp/ci/`，私钥路径限定在 `infra/secrets/`（均有路径校验）。

## 7. 日志与错误处理

- CLI 不输出 JSON 日志，错误以文本输出到 stderr 并返回退出码 1。
- `ci-watch` 使用 `[ci-watch]` 前缀输出进度到 stdout/stderr；网络错误、限流与 5xx 进行有限次退避重试（最多 5 次）；重定向手动处理且跨主机跳转去掉 `Authorization` 头。
- `apifox` 配置或 API 错误抛出 `ApifoxError`，由 CLI 捕获并返回 1。

## 8. 测试与门禁

- 测试文件：`tests/test_apifox.py`、`tests/test_cli.py`、`tests/test_contracts.py`、`tests/test_stub_gen.py`、`tests/test_hygiene.py`、`tests/test_vector_config.py`（含 `tests/fixtures/`）。
- 定向测试与子命令：

```bash
uv run --package wcow-repo-tools pytest tools/repo-tools/tests
uv run --package wcow-repo-tools ruff check tools/repo-tools
uv run --package wcow-repo-tools wcow-tools check-contracts
uv run --package wcow-repo-tools wcow-tools generate-stubs --check
uv run --package wcow-repo-tools wcow-tools test-hygiene
```

## 9. 变更注意事项

- 修改契约后必须重新执行 `generate-stubs` 并提交四份生成文件；生成文件禁止手工修改。
- `contracts.py` 中的 `ERROR_CODES`、`LOG_SERVICES`、`EVENT_TYPES`、`ERROR_MESSAGE_SCHEMA_SUFFIX`、`POST_BODY_ALLOWED_OPERATION_IDS`、`PATCH_BODY_ALLOWED_OPERATION_IDS` 等常量必须与契约文件保持一致；新增错误码需同步 `ERROR_CODES`、`error.schema.json`、`errors.json` 与 Java `ErrorCode`，新增返回响应体的 POST/PATCH 例外需登记对应白名单常量。
- Python 使用 ruff 与 mypy 严格检查，公开函数需 docstring 与完整类型注解。
- `ci_watch.py` 私钥与输出目录有路径越界校验，修改时不得放宽到 `infra/secrets/` 与 `temp/` 之外。

## 10. 关联文档

- [AGENTS.md](../../AGENTS.md)
- [docs/contract-spec.md](../contract-spec.md)
- [docs/test-maintenance-spec.md](../test-maintenance-spec.md)
- [docs/engineering-spec.md](../engineering-spec.md)
- 契约：`contracts/` 下全部四组目录
