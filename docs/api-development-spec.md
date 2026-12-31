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
- PATCH 局部更新请求体媒体类型必须为 `application/merge-patch+json`（RFC 7386），字段值为 `null` 表示删除该字段；控制器必须显式声明 `consumes`。

## 4. 状态码

- 允许：200、201、202、204、400、401、403、404、405、409、415、422、429、500、502、503、504。
- 参数与语义校验失败统一 400；禁止 200 包装业务错误码。
- 405 响应必须携带 `Allow` 响应头（RFC 9110 MUST）；429 响应必须携带 `Retry-After` 响应头。
- 全部 4xx 与 5xx 响应必须返回错误响应体，禁止空响应体；405、415、422、429 为框架级响应，不在每个 operation 重复声明。
- `/api/v1/**` 的 4xx 与 5xx 响应引用统一错误 schema（`contracts/common/problem.schema.json`）；`/mcp/**` 响应引用 `contracts/common/error.schema.json`。

## 5. 响应体

- 成功直接返回资源或集合，不套 `{code,data}` 信封。
- `/api/v1/**` 错误响应 `Content-Type` 必须为 `application/problem+json`，结构遵循 RFC 9457：必含 `type`、`title`、`status`、`detail`、`instance`；扩展成员保留 `code`、`traceId`、`retryable`、`details`。
- `type` 为稳定错误类型 URI：`https://wcow.local/errors/{kebab-case-code}`。
- MCP 工具错误继续使用 `ErrorDto` 与 `contracts/common/error.schema.json`，不使用 problem 媒体类型。

## 6. 集合与分页

- 列表为 GET + 查询参数。
- 偏移分页：`page` 默认 1、`size` 默认 10、最大 100；响应 `total`、`totalPages`、`list`。
- 事件与审计为游标分页：`afterSeq` 或 `cursor` + `limit`。

## 7. 过滤与排序

- 过滤用查询参数；排序 `sort=field,-field`（`-` 表示降序）。
- 过滤与排序参数在 OpenAPI 逐个声明。
- 取值有限且已定义的查询参数必须声明 `enum`。
- `sort` 参数必须在 `description` 声明 `field,-field` 语法并配置 `pattern` 约束。

## 8. 标识与时间

- 资源 ID 为字符串；时间统一 RFC 3339 UTC；HTTP 响应中的 Long 序列化为字符串。

## 9. 缓存与幂等

- 详情类 GET（单资源读取）必须声明 `304` 响应与 `ETag` 响应头，支持 `If-None-Match` 条件请求；集合 GET 不强制。
- 创建类 POST 接受 `Idempotency-Key` 请求头，同键重复提交返回首次结果。
- 幂等键作用域为「方法 + 路径」；同键不同请求体返回 `422`；重放响应必须携带 `Idempotency-Replayed: true` 响应头（IETF draft-ietf-httpapi-idempotency-key-header）。

## 10. 文档

- `contracts/http/openapi.yaml` 为唯一事实来源，版本基线 OpenAPI 3.1.x 并跟进最新 patch（当前 3.1.2）；升级大版本必须先出方案。
- 每个操作声明 `operationId`、`tags`、`summary`、成功响应与错误响应。
- `components.securitySchemes` 声明 `bearerAuth`；`servers` 为 `http://localhost:8080`。
- 免鉴权操作必须显式声明 `security: []`，禁止隐式继承全局 `security`；契约鉴权声明必须与实现一致。
- 未实现业务路径实际返回 501 + `ProblemDto`，OpenAPI 同时声明目标成功响应与 501；`/api/v1/health` 返回 200。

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

## 12. 权威基线

- 接口设计以最新官方标准为准；规则冲突时按 RFC MUST 级条款优先裁决。
- 引用标准：RFC 9110（HTTP 语义，取代 RFC 7231）、RFC 9457（错误问题详情，取代 RFC 7807）、RFC 5789（PATCH 方法）、RFC 7386（JSON Merge Patch）、IETF draft-ietf-httpapi-idempotency-key-header（幂等键请求头）、draft-ietf-httpapi-ratelimit-headers（限流响应头）、OpenAPI 3.1.x。
- 429 实施限流时启用 `RateLimit-Limit`、`RateLimit-Remaining`、`RateLimit-Reset` 响应头。
