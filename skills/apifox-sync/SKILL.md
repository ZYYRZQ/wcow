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
- `apifox sync` 自动为携带 `Authorization` 请求头的受保护接口写入自动刷新后置脚本：响应 401（或 403 且错误码为 `UNAUTHENTICATED`）时使用 `refreshToken` 调用 `PATCH /api/sessions/current` 并写回新令牌。
- 所有需要登录鉴权的接口必须在契约中引用 `components.parameters.Authorization`，`check-contracts` 强制校验；新增受保护接口禁止省略该参数，同步后自动挂载自动刷新脚本。
- Apifox 客户端需选中 `dev` 环境；`baseUrl` 缺省时脚本回退为 `http://localhost:8080`。

## 约束

- `contracts/http/openapi.yaml` 为唯一事实源，禁止在 Apifox 端手工编辑接口定义。
