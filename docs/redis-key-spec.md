# Redis key 规范

> 适用服务：全部接入 Redis 的服务（当前为 platform-app）
> 对应配置：`infra/compose/docker-compose.yml` 的 redis 服务

## 1. 目标与范围

- 冻结 Redis key 的命名前缀、类型、值格式、TTL、写入方与读取方，作为实现与评审的唯一依据。
- 冻结 Redis 启动参数与内存淘汰策略，避免静默淘汰破坏成员关系版本号与审计事件缓冲。
- 新增 key 必须先在本文件登记再写实现代码，未注册 key 禁止写入。

## 2. 命名总则

- 统一前缀 `wcow:`，冒号分层，段全小写，段内使用连字符（如 `task-schedule`）。
- `{xxx}` 为运行时参数占位，仅允许字母数字。
- 值格式：字符串、整数或 JSON；集合用 SET，队列用 LIST，锁用 STRING。
- 值禁止出现明文凭据；密钥引用一律占位符或摘要。
- 新 key 必须先登记注册表再使用；未注册 key 禁止写入。
- key 段仅保留业务含义，禁止 `ver`、`v` 等仅描述值类型或值含义的段；key 变更与本文档登记同步。

## 3. 全局配置

基础编排 redis 服务启动参数：

```yaml
command: ["redis-server", "--requirepass", "${REDIS_PASSWORD:-wcow}", "--appendonly", "yes", "--appendfsync", "everysec", "--maxmemory", "256mb", "--maxmemory-policy", "noeviction"]
```

- AOF 全环境开启：审计事件缓冲防丢失依赖（M4/M5 架构约定）。
- dev 数据目录 `E:\software\wcow\redis` 已挂载 `/data`；test 无挂载随 `down -v` 清理；prod 覆盖当前无数据卷，与 postgres 现状一致，真实部署前补齐。
- `docker-compose.dev.yml` 删除 redis 的 command 覆盖与「dev 开启 AOF」注释，继承基础编排。

## 4. key 注册表

| key | 类型 | 值 | TTL | 写入方 | 读取方 | 落地 | 用途 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| `wcow:session:{userId}` | STRING | 会话版本号整数 | 7 天 | platform-app（M2）登录 / 刷新 / 登出 | platform-app（M2）鉴权过滤器 | S3 | 单点会话版本，令牌 `ver` 必须等于当前值才放行 |
| `wcow:session:replay:{userId}:{oldVersion}` | STRING | 刷新后的新版本号整数 | 10 秒 | platform-app（M2）刷新 | platform-app（M2）刷新幂等 | S3 | 并发 / 重试刷新 10 秒窗口内返回当前版本令牌 |
| `wcow:idem:{key}` | STRING | 首次响应 JSON（`status`、`location`、`body`） | 24 小时 | platform-app（M2）幂等过滤器 | platform-app（M2）幂等过滤器 | S3 | `Idempotency-Key` 同键重复提交返回首次结果 |
| `wcow:team:{teamId}` | STRING | 团队成员关系版本号整数，初始 1 | 无 | platform-app（M2）成员加入成功后与成员移除时 INCR | platform-app（M2）会话校验 | S3 | 成员关系失效控制 |
| `wcow:team:members:{teamId}:{version}` | SET | 成员 userId 集合（含创建者） | 10 分钟 | platform-app（M2）缓存回填 | platform-app（M2）成员关系校验 | S3 | 成员集合缓存，版本号自增后旧 key 自然失效 |
| `wcow:invite:{code}` | STRING | JSON `{"teamId":..,"emailHash":..}` | 固定 24 小时 | `InviteService` 邀请码生成（SET NX，code 为 8 位大写字母数字，去除 I/O/0/1） | `InviteService` 加入校验，成功后 DEL | S3 | 邀请码，绑定团队与邮箱摘要 |
| `wcow:team:invite:{teamId}:{emailHash}` | STRING | 过期毫秒时间戳 | 24 小时 | `InviteService` 邀请邮件投递前写入 | `InviteService` 重复邀请校验 / 加入成功 DEL、`TeamService` 删除团队清理 | S3 | 同一团队 24 小时内防重复邀请同一邮箱 |
| `wcow:email:register:code:{emailHash}:{code}` | STRING | 发送时间毫秒时间戳 | 5 分钟 | `EmailCodeService` 注册发码 | `EmailCodeService` 校验成功 DEL | S3 | 注册邮箱验证码，一次性使用 |
| `wcow:email:password-reset:code:{emailHash}:{code}` | STRING | 发送时间毫秒时间戳 | 5 分钟 | `EmailCodeService` 密码重置发码 | `EmailCodeService` 校验成功 DEL | S3 | 忘记/修改密码邮箱验证码，一次性使用 |
| `wcow:audit:pending` | LIST | 审计事件 JSON（对齐 `audit_logs` 脱敏列约束） | 无 | `AuditLogService` 审计埋点 | `AuditPendingConsumer` 定时消费批量落库并裁剪 | S5 | 审计事件缓冲，MQ 仅发通知 |
| `wcow:mcp:tools:{service}` | STRING | 工具名与入参 schema 摘要 JSON | 5 分钟 | orchestrator（M11）工具发现 | orchestrator（M11）调用前读取 | S9 | 工具发现缓存 |
| `wcow:ws:sub:{taskId}` | SET | 订阅该 taskId 的 userId 集合 | 无（任务结束 DEL） | platform-app（M6）订阅管理 | platform-app（M6）事件分发 | S6 | WS 订阅关系 |
| `wcow:ws:push` | Pub/Sub 频道 | 六类事件帧 | 不适用 | orchestrator（M9）事件发布 | platform-app（M6）订阅分发 | S6 | WS 下行推送通道 |
| `wcow:lock:{name}` | STRING | Redisson 锁标识 | 锁 leaseTime（默认 30 秒，看门狗续期） | platform-app（M7）锁持有方 | 同写入方 | S14 | 分布式锁，name 示例 `task-schedule:{taskId}` |

`wcow:mcp:tools:{service}` 的 service 枚举：`mcp-code`、`mcp-intel`、`mcp-sandbox`、`proxy`（网关自有工具 `llm_chat` 等）。

## 5. 淘汰策略

- `maxmemory 256mb` + `maxmemory-policy noeviction`：内存写满时写命令报错并记 ERROR 日志，禁止静默淘汰版本号与审计缓冲。
- 带 TTL 的 key 到期自动删除；TTL 数值调整必须同步本文档。
- 无 TTL 的 key（版本号、审计缓冲、WS 订阅）由业务显式 DEL，禁止设置 TTL。
- Pub/Sub 频道不占用 key 空间，无 TTL 与 AOF 语义，仅作命名约定。

## 6. 变更规范

- 新增 key：先在本文档注册表登记，再写实现代码。
- 修改 TTL、值结构、写入方：同步更新注册表与本文档对应章节。
