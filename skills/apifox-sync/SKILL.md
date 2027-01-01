---
name: apifox-sync
description: 接口新增、修改、删除完成后同步 Apifox 并核查差异。契约改动后必须使用本 skill。
---

# Apifox 同步

## 触发条件

- `contracts/http/openapi.yaml` 中接口新增、修改或删除完成后。

## 执行流程

1. 核查当前差异：

```bash
uv run --package wcow-repo-tools wcow-tools apifox check
```

2. 存在 `missing` 或 `changed` 时同步：

```bash
uv run --package wcow-repo-tools wcow-tools apifox sync
```

3. 复核差异：

```bash
uv run --package wcow-repo-tools wcow-tools apifox check
```

4. 复核输出无差异退出码 0 视为完成；仅剩 `extra` 时人工在 Apifox 客户端删除对应接口；3 个忽略清单接口不参与差异判定。

## 后置脚本

- `apifox sync` 自动为 `POST /api/sessions`、`PATCH /api/sessions/current` 写入令牌提取后置脚本，写入环境变量 `accessToken`、`refreshToken`。
- `apifox sync` 自动为携带 `Authorization` 请求头的受保护接口写入自动刷新后置脚本：响应 401 未登录或 403 登录过期时使用 `refreshToken` 调用 `PATCH /api/sessions/current` 并写回新令牌。
- `apifox sync` 自动为非 `application/json` 的请求体补充显式 `Content-Type` 请求头，并把 Body 类型改为 `raw`、同步 `mediaType`，同时写入前置脚本在发送前强制覆盖 `Content-Type`；Apifox 自动生成的接口用例会保存独立的 `application/json` 请求体类型，只改接口定义或请求头仍会在运行用例时发送 `application/json` 导致 415，前置脚本可覆盖接口与用例两种运行方式。
- 所有需要登录鉴权的接口必须在契约中引用 `components.parameters.Authorization`，`check-contracts` 强制校验；新增受保护接口禁止省略该参数，同步后自动挂载自动刷新脚本。
- Apifox 客户端需选中 `dev` 环境；`baseUrl` 缺省时脚本回退为 `http://localhost:8080`。

## 差异判定

- `apifox check` 对比 `(method, path)` 的 `summary`、请求体媒体类型与显式 `Content-Type` 请求头，任一不一致均计入 `changed`。
- `.githooks/pre-commit` 在 `contracts/http/openapi.yaml` 被暂存时自动执行 `apifox check`，存在差异或校验失败时拦截提交。

## 约束

- `contracts/http/openapi.yaml` 为唯一事实源，禁止在 Apifox 端手工编辑接口定义。
- 最小化同步：`apifox sync` 禁止全量导入 OpenAPI，仅按 `(method, path)` 差异创建或更新接口；接口仅需新增或修改后置脚本时只改动脚本，禁止修改接口名称、描述、请求参数、请求头、请求体与响应定义等其他内容；无变化接口不发起更新请求。
- 脚本库复用：同一脚本复用在两个及以上接口时必须写入 Apifox 脚本库，接口改为引用脚本库条目，禁止在多个接口内联复制；脚本变更统一修改脚本库条目，仅单个接口使用的脚本保持内联。
