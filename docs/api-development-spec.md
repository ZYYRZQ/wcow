# 接口开发规范

## 1. 版本

- 路径前缀 `/api/v1`；破坏性变更升 `/api/v2`。
- `/mcp/{service}`、`/mcp/llm` 为 MCP 协议端点，不受 REST 资源规则约束。

## 2. 资源命名

- URI 只含小写 kebab-case 复数名词与 `{param}` 路径参数。
- 禁止动词段；资源嵌套不超过 2 层。
- 动作以子资源创建或资源删除表达：审批 = 创建 `approvals`，中止 = `DELETE /tasks/{taskId}`。

## 3. 方法语义

- GET 安全幂等且无请求体。
- POST 创建或提交返回 201 或 202 并带 `Location` 响应头。
- PUT 全量替换；PATCH 部分更新；DELETE 幂等返回 204 或 202。

## 4. 状态码

- 允许：200、201、202、204、400、401、403、404、405、409、415、429、500、502、503、504。
- 参数与语义校验失败统一 400；禁止 200 包装业务错误码。
- 全部 4xx 与 5xx 响应引用统一错误 schema。

## 5. 响应体

- 成功直接返回资源或集合，不套 `{code,data}` 信封。
- 错误统一 `ErrorDto`：`code`、`message`、`traceId`、`retryable`、`details`。

## 6. 集合与分页

- 列表为 GET + 查询参数。
- 偏移分页：`page` 默认 1、`size` 默认 10、最大 100；响应 `total`、`totalPages`、`list`。
- 事件与审计为游标分页：`afterSeq` 或 `cursor` + `limit`。

## 7. 过滤与排序

- 过滤用查询参数；排序 `sort=field,-field`（`-` 表示降序）。
- 过滤与排序参数在 OpenAPI 逐个声明。

## 8. 标识与时间

- 资源 ID 为字符串；时间统一 RFC 3339 UTC；HTTP 响应中的 Long 序列化为字符串。

## 9. 缓存与幂等

- GET 支持 `ETag` 与 `If-None-Match`。
- 创建类 POST 接受 `Idempotency-Key` 请求头，同键重复提交返回首次结果。

## 10. 文档

- `contracts/http/openapi.yaml` 为唯一事实来源，OpenAPI 3.1.0。
- 每个操作声明 `operationId`、`tags`、`summary`、成功响应与错误响应。
- `components.securitySchemes` 声明 `bearerAuth`；`servers` 为 `http://localhost:8080`。
- S1 业务路径实际返回 501 + `ErrorDto`，OpenAPI 同时声明目标成功响应与 501；`/api/v1/health` 返回 200。

## 11. Apifox 同步

- 流程：契约改动 → `wcow-tools apifox check` → `wcow-tools apifox sync` → `wcow-tools apifox check` 复核。
- 命令：`uv run --package wcow-repo-tools wcow-tools apifox check`、`uv run --package wcow-repo-tools wcow-tools apifox sync`。
- 忽略清单：`POST /mcp/mcp-code`、`POST /mcp/mcp-intel`、`POST /mcp/mcp-sandbox`，不参与差异判定。
- 删除处理：本地契约删除接口后 Apifox 端多余接口由开放 API 无法删除（无列表与删除端点），`check` 报 `extra` 后人工在 Apifox 客户端删除。
- Apifox 端禁止手工编辑接口定义，`contracts/http/openapi.yaml` 为唯一事实源。

### 11.1 目录分层规则

- 每个 operation 必须声明 `x-apifox-folder`，值为 `<服务目录名>/<feature 目录名>`，至少两级，每段为小写 kebab-case（`^[a-z][a-z0-9-]*(/[a-z][a-z0-9-]*)+$`）。
- 目录不参与 `apifox check` 比对；每次 `apifox sync` 覆盖导入时按 `x-apifox-folder` 同步接口所属目录。
- 映射表（按 tag）：

| tag | x-apifox-folder |
| --- | --- |
| health | platform-java/health |
| users | platform-java/user |
| sessions | platform-java/auth |
| teams | platform-java/team |
| invitations | platform-java/team |
| team-memberships | platform-java/team |
| projects | platform-java/project |
| tasks | platform-java/tasks |
| approvals | platform-java/approvals |
| events | platform-java/events |
| audit-events | platform-java/audit-events |
| metrics | platform-java/metrics |
| mcp | platform-java/gateway |

- 未实现 feature 的 tag 目录暂用 tag 名，代码 feature 目录落地后更新本表与 `openapi.yaml`。
