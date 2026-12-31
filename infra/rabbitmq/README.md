# RabbitMQ 拓扑说明

> 对应目录：`infra/rabbitmq/`
> 对应编排：`infra/compose/docker-compose.yml` 的 rabbitmq 服务

## 1. 文件说明

| 文件 | 作用 |
| --- | --- |
| `definitions.json` | 交换机、队列、绑定与死信参数声明，节点就绪后导入 |
| `rabbitmq.conf` | 节点配置：限制 guest 仅本地访问 |
| `entrypoint.sh` | 容器入口脚本：降权启动 broker，等待节点就绪后执行 `rabbitmqctl import_definitions` 导入拓扑 |

三个文件均以只读 bind 方式挂载到容器 `/etc/rabbitmq/`，账号由 `RABBITMQ_DEFAULT_USER` / `RABBITMQ_DEFAULT_PASS` 环境变量生成，definitions 不含 `users` 与 `permissions` 块，避免与可变环境变量冲突。

## 2. 拓扑表

| 对象 | 类型 | 参数/路由键 | 发布方 | 消费方 | 落地 | 用途 |
| --- | --- | --- | --- | --- | --- | --- |
| 交换机 `wcow.task` | direct durable | rk `task` | platform-app（M8 Webhook、M2 手动下发） | 无（路由到队列） | S14 | 任务消息入口 |
| 交换机 `wcow.event` | direct durable | rk `event` | platform-app（M4 审计埋点） | 无（路由到队列） | S5 | 审计通知入口 |
| 交换机 `wcow.dlx` | direct durable | rk `task`、`event` | 业务队列死信投递 | 无（路由到队列） | S14 | 死信收集 |
| 队列 `wcow.task` | classic durable | DLX `wcow.dlx` rk `task` | `wcow.task` | platform-app（M7 调度消费者） | S14 | 任务队列 |
| 队列 `wcow.event` | classic durable | DLX `wcow.dlx` rk `event` | `wcow.event` | platform-app（M5 事件消费者） | S5 | 事件队列（通知触发 Redis 拉取） |
| 队列 `wcow.dlq` | classic durable | 无 | `wcow.dlx` | platform-app（M7 死信重放） | S14 | 死信队列 |

## 3. 设计决策

- 队列用 classic durable：延迟队列以消息 TTL + DLX 实现（classic 队列支持逐消息 TTL），单节点部署 quorum 无高可用收益。
- 通知消息轻量：`wcow.event` 上仅发通知帧（taskId 与条数），审计正文在 Redis `wcow:audit:pending`，MQ 故障不丢审计。
- 延迟队列不在 S2 预声明：S14 以 TTL + DLX 模式新增 `wcow.task.delay` 队列（死信回 `wcow.task`），届时更新 `definitions.json` 并同步本 README 与 `docs/modules/infra.md` 第 4 节。
- 不使用 `rabbitmq_delayed_message_exchange` 插件：官方已停止维护，消息存于 Mnesia 单节点单副本，RabbitMQ 4.3/4.4 起移除 Mnesia 后不可用；替代实现 `rabbitmq_delayed_queue` 仅商业版 Tanzu RabbitMQ 提供；官方 `rabbitmq:4-management` 镜像不内置该插件，需另行下载 `.ez` 插件文件，违背固定官方镜像与零额外组件的约束。
- 死信重放：M7 读取 `x-death` 头中的原始交换机与路由键重发布。

## 4. 加载机制

- `entrypoint.sh` 以 `rabbitmq-server` 启动 broker，`rabbitmqctl await_startup` 等待节点就绪后执行 `rabbitmqctl import_definitions /etc/rabbitmq/definitions.json`，幂等合并。
- 不使用 `rabbitmq.conf` 的 `management.load_definitions`：设置该项后 RabbitMQ 会跳过默认用户与 vhost 的初始化，导致 `RABBITMQ_DEFAULT_USER` / `RABBITMQ_DEFAULT_PASS` 环境变量失效（与硬编码用户冲突）；改为就绪后导入可同时保留环境变量账号。
- dev 持久化 mnesia（固定节点名 `rabbit@rabbitmq`）下重复导入不产生重复对象。
- test 环境无持久化，`down -v` 后重建即空节点重新导入。

## 5. 变更规范

- 修改 `definitions.json` 必须同步更新本 README、`docs/modules/infra.md` 第 4 节配置项。
- 已存在队列的 `arguments` 变更经幂等导入不生效，需删除队列重建；新增拓扑对象直接追加。
- 拓扑对象命名沿用 `wcow.` 前缀。

## 6. 关联文档

- [docs/redis-key-spec.md](../../docs/redis-key-spec.md)
- [docs/modules/infra.md](../../docs/modules/infra.md)
- [docs/engineering-spec.md](../../docs/engineering-spec.md)
