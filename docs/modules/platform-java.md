# platform-java 模块文档

> 对应代码目录：`services/platform-java/`
> 最后核对日期：2027-01-01

## 1. 模块定位与职责边界

`platform-java` 是合并后的单一 Gradle 项目、单一 Spring Boot 服务、单一 JAR、单一进程与单一端口 8080，服务名保留 `platform-app`，统一使用 Spring WebFlux（响应式栈，移除 Spring MVC）。

- 负责：`/api/health` 健康检查、请求级 traceId/step 解析与响应头回写、HTTP 异常到 `ErrorMessageDto`（仅 `message`，`application/json`）的统一映射、统一 JSON 日志输出、`/mcp/{service}` 代理转发与 SSE 载荷提取、MCP 协议版本校验（`2025-11-25`）、上游错误归一化、`/mcp/llm` 协议桩；S3 新增单账号注册登录、JWT 签发刷新、单点会话、团队 CRUD、邀请码生成加入、成员移除、项目 CRUD 与仓库绑定、双角色判定（`isCreator` / `isMember`）、POST 幂等重放（请求体哈希冲突 422 与重放标记头）、详情 ETag/304 条件请求、未实现业务路径 501 占位；新增 SMTP 邮件抽象、邮箱验证码（注册与密码重置场景）、忘记密码与修改密码、团队邀请邮件化、注册/登录/密码/邀请审计事件缓冲与定时消费落库。
- 不负责：业务编排（在 `orchestrator`）、MCP 工具真实实现（三服务当前为 stub）、模型真实调用（`llm_chat` 返回 `NOT_IMPLEMENTED`）、任务与事件持久化（S5 及以后）。
- 边界：源码树划分为 `com.wcow.platform.common`、`com.wcow.platform.config`、`com.wcow.platform.feature`、`com.wcow.platform.gateway`、`com.wcow.platform.logging`、`com.wcow.platform.web` 与根包启动类；`common..`、`config..` 不依赖 `feature..` 与 `gateway..`，`feature` 各模块只允许依赖其他模块的 `api` 包（`auth→user.api/email.api/audit.api`、`user→email.api/audit.api`、`team→project.api/user.api`、`project→team.api`），`email`、`audit`、`health` 不依赖其他 feature 包，`gateway..` 不依赖 `feature..` 与 `config..`，`web..` 与 `logging..` 只依赖 `common..`、Spring（含 Spring Data Redis）与 Log4j2。

## 2. 目录结构

```text
platform-java/
├── build.gradle                                   # 单项目构建脚本：WebFlux、Log4j2、Redis、MyBatis-Plus、PostgreSQL、Spotless、bootJar 固定 platform-app.jar
├── settings.gradle                                # 根项目 wcow-platform，无子模块 include
├── gradle.properties                              # org.gradle.warning.mode=fail
├── Dockerfile                                     # 多阶段构建：gradle:9-jdk25 构建，eclipse-temurin:25-jre 运行，EXPOSE 8080
├── gradlew / gradlew.bat / gradle/wrapper/
└── src/
    ├── main/
    │   ├── java/com/wcow/platform/
    │   │   ├── PlatformApplication.java           # 根包启动入口，解析日志级别并启动应用
    │   │   ├── common/
    │   │   │   ├── context/SubjectContext.java     # 请求级登录用户上下文
    │   │   │   ├── dto/PageDto.java               # 通用分页载体 total/list 字符串化
    │   │   │   ├── error/{ErrorCode.java,ErrorDto.java,ErrorMessageDto.java,PlatformException.java}
    │   │   │   ├── logging/LogLevelResolver.java
    │   │   │   ├── mail/{MailMessage.java,IMailSender.java,MailMessageValidator.java,SmtpMailSender.java} # SMTP 邮件抽象与实现
    │   │   │   ├── serialization/{JsonSerializer.java,JsonSerializationException.java} # JSON 统一配置与序列化门面
    │   │   │   ├── trace/{TraceConstant.java,TraceContextDto.java}
    │   │   │   └── util/{BcryptUtil.java,DigestUtil.java,RedisUtil.java,RespUtil.java} # BCrypt 密码哈希、SHA-256 摘要、Redis 访问统一入口、控制器阻塞调用与响应组装工具
    │   │   ├── config/{MybatisPlusConfig.java,SchedulingConfig.java} # MapperScan、PostgreSQL 分页插件与定时任务开关
    │   │   ├── feature/
    │   │   │   ├── auth/{JwtProperties.java,JwtUtil.java,SessionService.java,AuthWebFilter.java,AuthPaths.java,SessionController.java,PasswordResetService.java,PasswordResetController.java}
    │   │   │   ├── auth/constant/PasswordResetNoticeConstant.java
    │   │   │   ├── auth/dto/{SessionDto.java,SessionCreateDto.java,SessionRefreshDto.java,TokenPairDto.java,PasswordResetCreateDto.java,PasswordChangeDto.java}
    │   │   │   ├── email/api/{EmailCodeScene.java,EmailCodeRules.java,IEmailCodeService.java}
    │   │   │   ├── email/{EmailCodeService.java,constant/EmailCodeConstant.java}
    │   │   │   ├── audit/api/IAuditLogService.java
    │   │   │   ├── audit/{AuditPendingEvent.java,AuditDetailTypeHandler.java,AuditLogEntity.java,AuditLogMapper.java,AuditLogService.java,AuditPendingConsumer.java}
    │   │   │   ├── health/{HealthController.java,HealthDto.java}
    │   │   │   ├── user/{UserEntity.java,UserMapper.java,UserService.java,UserController.java,EmailCodeController.java}
    │   │   │   ├── user/constant/UserCongratulationConstant.java
    │   │   │   ├── user/dto/{UserDto.java,UserCreateDto.java}
    │   │   │   ├── user/api/IUserService.java      # 对外登录校验、邮箱查询与密码更新接口
    │   │   │   ├── team/{TeamEntity.java,TeamMemberEntity.java,TeamMapper.java,TeamMemberMapper.java,TeamService.java,InviteService.java,TeamController.java}
    │   │   │   ├── team/constant/TeamInviteMailConstant.java
    │   │   │   ├── team/dto/{TeamDto.java,TeamUpdateDto.java,TeamListDto.java,InvitationDto.java,InviteValueDto.java,TeamMembershipDto.java}
    │   │   │   ├── team/api/ITeamService.java      # 对外成员判定与所属团队 id 查询接口
    │   │   │   ├── project/{ProjectEntity.java,ProjectMapper.java,ProjectService.java,ProjectController.java}
    │   │   │   ├── project/dto/{ProjectDto.java,ProjectCreateDto.java,ProjectUpdateDto.java,ProjectListDto.java}
    │   │   │   └── project/api/IProjectService.java # 对外按团队清理项目接口
    │   │   ├── gateway/
    │   │   │   ├── config/{GatewayConfig.java,UpstreamProperties.java}
    │   │   │   ├── contract/ToolCatalogGen.java   # 由 wcow-tools generate-stubs 生成，禁止手工修改
    │   │   │   ├── error/McpErrorNormalizer.java
    │   │   │   ├── llm/LlmToolController.java
    │   │   │   └── proxy/{McpProtocolConstant.java,McpProxyClient.java,McpProxyController.java,ProxyResult.java}
    │   │   ├── logging/{JsonLogLayout.java,TraceContextLog.java}
    │   │   └── web/{TraceContextWebFilter.java,PlatformExceptionHandler.java,IdempotencyWebFilter.java,NotImplementedStubController.java}
    │   └── resources/
    │       ├── application.yml                    # 端口 8080、关闭 banner、统一前缀 /api、数据源、Redis、JWT、上游地址、仅暴露 health
    │       └── log4j2-spring.yaml                 # Root 级别引用 wcow.log.level，Console 使用 JsonLogLayout
    └── test/java/com/wcow/platform/
        ├── architecture/{ArchitectureTest.java,ErrorCodeContractTest.java,ToolCatalogContractTest.java}
        ├── common/trace/TraceContextDtoTest.java
        ├── common/util/{BcryptUtilTest.java,RespUtilTest.java}
        ├── feature/health/HealthControllerTest.java
        ├── feature/auth/{AuthFlowIntegrationTest.java,JwtUtilTest.java,SessionServiceTest.java,AuthWebFilterTest.java,SessionControllerTest.java,PasswordResetServiceTest.java,PasswordResetControllerTest.java}
        ├── feature/user/{UserServiceTest.java,UserControllerTest.java,EmailCodeControllerTest.java}
        ├── feature/email/EmailCodeServiceTest.java
        ├── feature/audit/{AuditLogServiceTest.java,AuditPendingConsumerTest.java}
        ├── feature/team/{TeamServiceTest.java,InviteServiceTest.java,TeamControllerTest.java}
        ├── feature/project/{ProjectServiceTest.java,ProjectControllerTest.java}
        ├── logging/JsonLogLayoutTest.java
        ├── web/{TraceContextWebFilterTest.java,PlatformExceptionHandlerTest.java,IdempotencyWebFilterTest.java,NotImplementedStubControllerTest.java}
        ├── gateway/{McpProxyControllerTest.java,LlmToolControllerTest.java,McpProxyClientTest.java,McpErrorNormalizerTest.java}
        └── support/LogCapture.java                # 测试用日志捕获器，service 固定 platform-app
```

## 3. 关键入口与处理流程

- 启动入口 `PlatformApplication.main`：读取 `WCOW_LOG_LEVEL` 原始值，调用 `LogLevelResolver.apply()` 写入系统属性 `wcow.log.level`；创建 `SpringApplication` 并注册监听 `ApplicationEnvironmentPreparedEvent` 的启动日志监听器，在日志系统初始化后执行，非法值先输出 WARN（提示回退 INFO），再输出 INFO 日志“日志级别已生效: `<级别>`”，随后调用 `application.run`。
- 请求流程：`TraceContextWebFilter`（`@Order(Ordered.HIGHEST_PRECEDENCE)`）读取 `X-Trace-Id`（缺失或空白生成去连字符 32 位 UUID）与 `X-Trace-Step`（缺失、非法或小于 1 归一为 1），写入 exchange 属性 `wcow.traceContext` 与响应头；`doFinally` 按状态码记录访问日志（`request completed method=... path=... status=... durationMs=...`）；`/api/health` 与 `/api/actuator/health`（按 `pathWithinApplication` 判定应用内路径 `/health`、`/actuator/health`）状态码小于 400 时不输出访问日志。
- 幂等流程：`IdempotencyWebFilter`（`@Order(Ordered.HIGHEST_PRECEDENCE + 5)`）仅拦截携带 `Idempotency-Key` 的 POST，校验 key 长度 1 到 64 且仅含 `[A-Za-z0-9_-]`；读取请求体计算 SHA-256 哈希并通过请求装饰器回放给下游，命中 `wcow:idem:{key}` 时同哈希按缓存 JSON 重放首次状态码、Location、内容类型与响应体并追加 `Idempotency-Replayed: true` 响应头，不同哈希返回 422 `IDEMPOTENCY_CONFLICT`；未命中时用 `ServerHttpResponseDecorator` 捕获 `writeWith` 与 `setComplete` 响应并在状态码小于 500 且不为 401 与 403 时写入缓存（含请求哈希与内容类型，TTL 24 小时，空响应体同样缓存，401 与 403 不缓存避免鉴权结果被重放），写缓存失败仅记 ERROR 日志不影响本次响应；错误响应统一为 `ErrorMessageDto`（仅 `message`，`application/json`）。
- 鉴权流程：`AuthWebFilter`（`@Order(Ordered.HIGHEST_PRECEDENCE + 10)`）以 `pathWithinApplication` 应用内路径按 `AuthPaths` 白名单放行 `/health`、`/actuator/health`、`/mcp/**`、`POST /users`、`POST /sessions`、`PATCH /sessions/current`、`POST /email-codes/registrations`、`POST /email-codes/password-resets`、`POST /password-resets`（对外路径经 `spring.webflux.base-path` 自动携带 `/api` 前缀）；白名单携带 Authorization 时仅做忽略过期的签名解析写入 `SubjectContext`，失败只记 DEBUG；受保护请求提取 Authorization（兼容 `Bearer ` 大小写不敏感与裸 token），调用 `SessionService#auth` 校验令牌签名、过期时间与 Redis 会话版本，通过后写入 `SubjectContext.ATTRIBUTE_USER_ID`；缺少令牌或令牌解析失败写 401 `未登录`，令牌解析成功但 JWT 过期或会话版本失效写 403 `登录过期`，其他异常与 Redis 异常写 500 `服务内部错误`（均返回 `ErrorMessageDto`）。
- 会话流程：`SessionService#generate` 以 `AtomicLong` 生成单调递增版本号并写入 `wcow:session:{userId}`（TTL 7 天），用同一版本号签发 access/refresh；`auth` 要求令牌 `ver` 等于 Redis 当前版本；`auth` 与 `refresh` 解析 `sub` 非十进制数字返回 401 `未登录`，版本失效返回 403 `登录过期`；`refresh` 首次轮换版本并写 `wcow:session:replay:{userId}:{oldVersion}`（TTL 10 秒），版本不一致时 replay 命中且等于当前版本才幂等补发；`logout` 宽松解析 refresh 失败再解析 access，推进版本号使全部旧令牌失效；`invalidateUser` 直接推进版本号使指定用户全部旧令牌失效；单账号再次登录直接覆盖版本号，实现单点登录。
- 注册登录流程：`UserService#create` 邮箱与 displayName 去空白转小写，校验 `IEmailCodeService#verify` 注册验证码通过后 BCrypt（强度 12）哈希写入 `users`，PG 23505 映射 409；注册成功向 `wcow:audit:pending` 写入 `user.register` 审计事件并发送祝贺邮件，邮件失败仅记 ERROR 不阻断注册；`UserService#authenticate` 校验邮箱密码，密码或邮箱错误返回 400 `INVALID_ARGUMENT`（`message=邮箱或密码错误`），校验通过后由 `SessionController#create` 写入 `auth.login` 审计事件并签发会话，`PATCH /api/sessions/current` 刷新（refreshToken 解析失败 401 `未登录`，过期或会话版本失效 403 `登录过期`），`DELETE /api/sessions/current` 登出。
- 邮箱验证码流程：`EmailCodeService#send` 去空白转小写并校验邮箱格式，按场景前缀 + 邮箱 SHA-256 摘要扫描未过期 key，剩余 TTL ≥ 240 秒返回 429；生成 6 位数字码写入 `wcow:email:{register|password-reset}:code:{emailHash}:{code}`（TTL 5 分钟）后经 `IMailSender` 投递，邮件失败回滚验证码；`verify` 校验存在后 DEL，DEL 成功才返回 true。
- 密码重置与修改流程：`PasswordResetService#reset` 校验邮箱存在与密码重置验证码，BCrypt 编码新密码后两次调用 `SessionService#invalidateUser` 推进版本号，更新 `users.password_hash`，写 `auth.password-reset` 审计事件并发送密码重置通知邮件；`change` 要求邮箱属于当前登录用户（否则 404 用户不存在），流程相同并写 `auth.password-change`；通知邮件失败返回 502，不回滚密码更新与会话失效。
- 团队与邀请流程：`TeamService` 负责团队 CRUD、`isCreator` 与 `isMember`；`isMember` 读取 `wcow:team:{teamId}` 版本号（缺省 1）并检查 `wcow:team:members:{teamId}:{version}`，未命中时回查创建者与 `team_members` 回填集合并 EXPIRE 600 秒；`removeMember` 删除成员后 INCR 版本号使旧缓存失效；`InviteService#create` 校验创建者、被邀请邮箱非创建者/成员、`wcow:team:invite:{teamId}:{emailHash}` 不存在（非创建者返回 404 `团队不存在`），生成 8 位免混淆邀请码（`SecureRandom`，字符集去除 I、O、0、1），`SET NX EX` 写入 `wcow:invite:{code}`（值 JSON `{"teamId":..,"emailHash":..}`，TTL 固定 24 小时）与防重复记录后投递含 `?code=` 链接的邀请邮件，邮件失败保留两条 Redis 记录；`join` 校验登录用户邮箱摘要一致（不一致返回 404 `邀请码不存在或已过期`）后加入团队，INCR 版本号使成员集合缓存立即失效，再删除邀请码与防重复记录；团队详情非成员、更新/删除/移除成员/发邀请非创建者均返回 404 `团队不存在`；`TeamService#delete` 清理 `wcow:invite:*` 中属于该团队的值与 `wcow:team:invite:{teamId}:*`。
- 审计流程：`AuditLogService#record` 构造 `AuditPendingEvent`（`actorType` 固定 0）序列化后 `rPush` 到 `wcow:audit:pending`，异常只记 ERROR 不抛出；`AuditPendingConsumer#flush` 每 5 秒取最多 100 条，逐条反序列化并校验必填字段，映射 `AuditLogEntity` 经 `AuditLogDetailTypeHandler` 以 PostgreSQL jsonb 写入 `audit_logs`，任一条插入失败终止本轮不裁剪，全部处理成功后 `lTrim` 裁剪已消费条目，非法条目记 ERROR 跳过并随整批裁剪。
- 邮件流程：`common/mail` 提供 `MailMessage`、`IMailSender`、`MailMessageValidator` 与 `SmtpMailSender`；`SmtpMailSender` 发件人取 `spring.mail.username`，host 未配置时启动不失败、发信返回 502 `UPSTREAM_ERROR`，host 已配置时启动校验端口、用户名、密码与发件人完整性；发送异常映射 502。
- 项目流程：`ProjectController` 在创建、详情、更新、删除前调用 `ITeamService#isMember` 执行团队权限判定，非成员返回 404 `团队不存在`；控制器 `SubjectContext` 缺失统一抛出 500 `服务内部错误`；项目列表先经 `ITeamService#listTeamIdsByUser` 查询用户所属团队 id 集合再交给 `ProjectService#pageMyProjects` 分页；`ProjectService` 负责创建、分页、详情、局部更新与删除，`repoUrl` 去空白，空串转 null，全空白 400，非空值重复（23505）返回 409；删除在事务内按 `secrets` → `tasks` → `projects` 顺序清理，`audit_logs` 与 `events` 保留；团队删除时 `TeamService#delete` 调用 `IProjectService#deleteByTeamId` 在同一事务内清理全部项目。
- 异常流程：`PlatformExceptionHandler` 处理 `PlatformException`（按 `ErrorCode` 映射状态码，5xx 记录 ERROR、4xx 不额外记录）、`ResponseStatusException`（按状态码映射 400 `INVALID_ARGUMENT`、401 `UNAUTHENTICATED`、403 `LOGIN_EXPIRED`、404 `NOT_FOUND`、405 `METHOD_NOT_ALLOWED`、409 `CONFLICT`、415 `UNSUPPORTED_MEDIA_TYPE`、429 `RATE_LIMITED`、501 `NOT_IMPLEMENTED`、其余 `INTERNAL`，401 默认消息 `未登录`、403 默认消息 `登录过期`，并合并异常自带响应头如 405 的 `Allow`）、`WebExchangeBindException`（400 参数非法）与兜底 `Exception`（500 服务内部错误并记录 ERROR）；全部输出 `ErrorMessageDto` 与 `application/json`，`traceId` 优先取 exchange 属性中的追踪上下文，缺失时兜底生成去连字符 UUID 并写回属性，响应头 `X-Trace-Id` 由追踪过滤器回写。
- 未实现占位流程：`NotImplementedStubController` 映射 tasks（列表、创建、详情、删除）、tasks/{taskId}/approvals、tasks/{taskId}/events、audit-events、metrics/tasks 共 8 个操作，统一返回 501 `ErrorMessageDto`（`message=未实现`）。
- 代理流程：`McpProxyController.proxy` 校验服务名是否在 `wcow.gateway.upstreams` 中（否则返回 404 `ErrorDto`），校验协议版本（`initialize` 校验请求体 `params.protocolVersion`，其余校验 `MCP-Protocol-Version` 请求头，不匹配返回 400 `ErrorDto`），再调用 `McpProxyClient.forward` 转发；`McpProxyClient` 透传 `Mcp-Session-Id`、`Accept`、协议版本，并将下游 `X-Trace-Step` 设为当前 step + 1；`LlmToolController` 的参数非法与协议版本错误同样直接返回 `ErrorDto`。
- 响应处理：上游状态码 `>=400` 映射为 `UPSTREAM_ERROR`；`text/event-stream` 响应提取首个合法 JSON 的 `data:` 行后归一化；普通 JSON 响应经 `McpErrorNormalizer.normalizeToolResult` 与 `normalizeJsonRpcError` 归一化后返回；转发异常经 `onErrorResume` 转为 `ErrorDto` 并记录 ERROR 日志。
- LLM 桩流程：`LlmToolController.handle` 解析 JSON-RPC，`initialize` 返回协议版本与 `serverInfo`，`notifications/initialized` 返回 202，`tools/list` 返回 `ToolCatalogGen.LLM_CHAT_DESCRIPTOR_JSON` 描述符，`tools/call` 返回 `isError=true` 的 `NOT_IMPLEMENTED` 错误，未知方法返回 JSON-RPC `-32601`。
- 日志输出：`JsonLogLayout` 输出固定顺序字段 `timestamp`、`level`、`service`、可选 `traceId`+`step`、`logger`、`message`、可选 `error`；时间戳固定 `+08:00` 毫秒精度；`TRACE` 归一为 `DEBUG`、`FATAL` 归一为 `ERROR`。

## 4. 配置项与环境变量

| 名称 | 默认值 | 作用 | 来源文件 |
| --- | --- | --- | --- |
| `SERVER_PORT` | `8080` | 服务监听端口，Spring Boot 环境变量覆盖 `server.port` | `src/main/resources/application.yml` |
| `spring.webflux.base-path` | `/api` | 统一接口前缀：所有接口实际路径为 `/api/**`，删除此项即可去掉前缀，控制器与过滤器使用应用内路径 | `src/main/resources/application.yml` |
| `POSTGRES_HOST` | `postgres` | PostgreSQL 主机 | `application.yml` / `infra/compose/docker-compose.yml` |
| `POSTGRES_PORT` | `5432` | PostgreSQL 端口 | 同上 |
| `POSTGRES_DB` | `wcow` | 数据库名 | 同上 |
| `POSTGRES_USER` | `wcow` | 数据库用户 | 同上 |
| `POSTGRES_PASSWORD` | `wcow` | 数据库密码 | 同上 |
| `REDIS_HOST` | `redis` | Redis 主机 | `application.yml` / `infra/compose/docker-compose.yml` |
| `REDIS_PORT` | `6379` | Redis 端口 | 同上 |
| `REDIS_PASSWORD` | `wcow` | Redis 密码 | 同上 |
| `MAIL_HOST` | 空 | SMTP 主机，空表示未配置，启动不失败、发信返回 502 | `application.yml` |
| `MAIL_PORT` | `25` | SMTP 端口 | 同上 |
| `MAIL_USERNAME` | 空 | SMTP 用户名与发件人地址 | 同上 |
| `MAIL_PASSWORD` | 空 | SMTP 密码，不设真实默认值 | 同上 |
| `WEB_INVITE_URL` | `http://localhost:3000/invite` | 邀请邮件中的前端加入链接地址 | 同上 |
| `JWT_ACCESS_SECRET` | 无（必填，≥32 字节） | access 令牌 HS256 密钥 | `application.yml` / `infra/secrets/jwt.env` |
| `JWT_REFRESH_SECRET` | 无（必填，≥32 字节） | refresh 令牌 HS256 密钥 | 同上 |
| `wcow.jwt.prefix` | `bearer` | Authorization 令牌前缀，解析大小写不敏感 | `application.yml` / `JwtProperties` |
| `wcow.jwt.access.ttl` | `3600` | access 令牌有效期，秒 | `application.yml` / `JwtProperties` |
| `wcow.jwt.refresh.ttl` | `604800` | refresh 令牌有效期，秒 | `application.yml` / `JwtProperties` |
| `wcow.gateway.upstreams.mcp-code` | `http://mcp-code:9101/mcp` | 上游 mcp-code MCP 端点 | `application.yml` / `UpstreamProperties` |
| `wcow.gateway.upstreams.mcp-intel` | `http://mcp-intel:9102/mcp` | 上游 mcp-intel MCP 端点 | 同上 |
| `wcow.gateway.upstreams.mcp-sandbox` | `http://mcp-sandbox:9103/mcp` | 上游 mcp-sandbox MCP 端点 | 同上 |
| `WCOW_LOG_LEVEL` | `INFO` | 日志级别阈值，非法值回退 `INFO` | `PlatformApplication`、`LogLevelResolver` |
| `WCOW_ENV` | `dev` | 运行环境标识 | `infra/compose/docker-compose.yml` |
| `TZ` | `Asia/Shanghai` | 容器时区 | `infra/compose/docker-compose.yml` |
| `spring.main.banner-mode` | `off` | 关闭启动横幅，避免非 JSON 输出 | `src/main/resources/application.yml` |
| `management.endpoints.web.exposure.include` | `health` | 仅暴露健康检查端点 | `src/main/resources/application.yml` |
| `MCP-Protocol-Version`（请求头） | 无 | 非 `initialize` 请求必须等于 `2025-11-25` | `McpProtocolConstant` |
| `Mcp-Session-Id`（请求/响应头） | 无 | MCP 会话标识透传 | `McpProxyController`、`McpProxyClient` |

## 5. 依赖关系

- 运行时：Spring Boot WebFlux、Spring Boot Validation、Spring Boot Actuator、Spring Boot Data Redis、Spring Boot Mail、Spring Security Crypto、PostgreSQL JDBC 驱动、MyBatis-Plus Spring Boot 4 Starter 3.5.19 与 mybatis-plus-jsqlparser 3.5.19、Reactor Netty、Log4j2、Jackson 2 YAML（`jackson-dataformat-yaml`，解析 Log4j2 YAML 配置）（全局排除 Logback 与 `spring-boot-starter-logging`，排除 Netty 原生库以使用 JDK NIO）。
- 测试：JUnit 5、Spring Boot Test、Reactor Test、ArchUnit 1.5.1、Mockito。
- 包级依赖方向：`common..`、`config..` 不依赖 `feature..` 与 `gateway..`；`feature/auth..` 依赖 `feature/user/api..`、`feature/email/api..`、`feature/audit/api..`，`feature/user..` 依赖 `feature/email/api..`、`feature/audit/api..`，`feature/team..` 依赖 `feature/project/api..`、`feature/user/api..`，`feature/project..` 依赖 `feature/team/api..`，`feature/email..`、`feature/audit..` 与 `feature/health..` 不依赖其他 feature 包；`gateway..` 不依赖 `feature..` 与 `config..`；`web..` 与 `logging..` 只依赖 `common..`、Spring（含 Spring Data Redis）与 Log4j2。
- 合并后不再存在 `platform-common`、`platform-app`、`platform-gateway` 三个 Gradle 子项目及其互相依赖。

## 6. 对外契约与接口

| 接口 | 方法 | 说明 |
| --- | --- | --- |
| `/api/health` | GET | 返回 `{"status":"ok","service":"platform-app"}`，HTTP 200 |
| `/api/actuator/health` | GET | Actuator 健康检查端点（经 `spring.webflux.base-path` 携带 `/api` 前缀） |
| `/api/users` | POST | 注册用户（校验邮箱验证码），201 + `Location`，无响应体，唯一冲突 409 |
| `/api/email-codes/registrations` | POST | 表单 `email` 发送注册邮箱验证码（邮箱已注册 409），204 无响应体，验证码只入邮箱 |
| `/api/email-codes/password-resets` | POST | 表单 `email` 发送密码重置邮箱验证码（邮箱未注册 404），204 无响应体，验证码只入邮箱 |
| `/api/sessions` | POST | 邮箱密码登录并写 `auth.login` 审计，201 + `Location` 与仅含 `accessToken`、`refreshToken` 的会话载体，密码或邮箱错误 400 `邮箱或密码错误` |
| `/api/sessions/current` | PATCH | 用 refreshToken 刷新会话（免鉴权，`application/merge-patch+json`），200 返回新令牌对，refreshToken 解析失败 401 `未登录`、过期或会话版本失效 403 `登录过期` |
| `/api/sessions/current` | DELETE | 登出会话使旧令牌失效，204 无响应体，需鉴权，未登录 401、登录过期 403 |
| `/api/password-resets` | POST | 忘记密码重置（免登录），204 无响应体，推进会话版本并发送通知邮件 |
| `/api/users/current/password` | PUT | 修改当前登录用户密码，204 无响应体，需鉴权 |
| `/api/teams` | GET/POST | 我的团队分页列表（仅 `total`、`list`） / 表单 `name` 创建团队（201 + `Location`，无响应体） |
| `/api/teams/{teamId}` | GET/PATCH/DELETE | 团队详情（弱 ETag，支持 `If-None-Match` 304）/ 仅创建者可改名（`application/merge-patch+json`，204 无响应体）/ 仅创建者可删除（204 无响应体） |
| `/api/teams/{teamId}/invitations` | POST | 仅创建者以表单 `email` 向被邀请人邮箱发送含 8 位邀请码的加入链接邮件（201 + `Location` 指向团队，无响应体） |
| `/api/team-memberships` | POST | 表单 `code` 使用邀请码加入团队（校验当前用户邮箱与邀请邮箱摘要一致，201 + `Location`，无响应体） |
| `/api/teams/{teamId}/members/{userId}` | DELETE | 仅创建者移除成员（204 无响应体） |
| `/api/projects` | GET/POST | 所属团队项目分页列表（仅 `total`、`list`） / 创建项目（201 + `Location`，无响应体） |
| `/api/projects/{projectId}` | GET/PATCH/DELETE | 项目详情（弱 ETag，支持 `If-None-Match` 304）/ 局部更新（`application/merge-patch+json`，204 无响应体）/ 删除（204 无响应体） |
| `/api/tasks`、`/api/tasks/{taskId}`、`/api/tasks/{taskId}/approvals`、`/api/tasks/{taskId}/events`、`/api/audit-events`、`/api/metrics/tasks` | 按契约 | 尚未实现，统一返回 501 `ErrorMessageDto`（`message=未实现`） |
| `/api/mcp/{service}` | POST | 代理到 `wcow.gateway.upstreams` 配置的上游服务，`service` 为 `mcp-code`/`mcp-intel`/`mcp-sandbox` |
| `/api/mcp/llm` | POST | LLM 工具 MCP 协议桩：`initialize`、`notifications/initialized`、`tools/list`、`tools/call` |
| 其他路径 | 任意 | 未匹配路径返回 404 与 `ErrorMessageDto`（`message=资源不存在`） |

- 统一协议版本：`2025-11-25`（`McpProtocolConstant.VERSION`），不匹配返回 400 `ErrorDto`。
- HTTP `/api/**` 错误结构对应 `contracts/common/error-message.schema.json`（`application/json`，仅 `message`）；MCP 工具错误结构对应 `contracts/common/error.schema.json`；日志结构对应 `contracts/common/log.schema.json`，`service` 固定 `platform-app`。
- 请求/响应追踪头：`X-Trace-Id`、`X-Trace-Step`；幂等请求/响应头：`Idempotency-Key`、`Idempotency-Replayed`；条件请求头：`If-None-Match`。
- Redis key 均已在 `docs/redis-key-spec.md` 登记：`wcow:session:{userId}`、`wcow:session:replay:{userId}:{oldVersion}`、`wcow:team:{teamId}`、`wcow:team:members:{teamId}:{version}`、`wcow:invite:{code}`、`wcow:team:invite:{teamId}:{emailHash}`、`wcow:email:register:code:{emailHash}:{code}`、`wcow:email:password-reset:code:{emailHash}:{code}`、`wcow:audit:pending`、`wcow:idem:{key}`。
- `ToolCatalogGen.SERVICE_TOOLS` 与 `LLM_CHAT_DESCRIPTOR_JSON` 为生成内容，禁止手工修改。

## 7. 日志与错误处理

- 日志框架：Log4j2，`log4j2-spring.yaml` 的 Root 级别为 `${sys:wcow.log.level:-INFO}`，Console 使用 `JsonLogLayout service="platform-app"`；插件注册由 `log4j-core` annotationProcessor 生成，不使用 `packages` 扫描。
- 追踪上下文在 Reactor 回调中由 `TraceContextLog` 显式写入/清理 `ThreadContext`，避免线程切换丢字段。
- 访问日志由 `TraceContextWebFilter` 记录：5xx 记 ERROR、4xx 记 WARN、其余记 INFO，带当前请求 `traceId` 与 `step`；`/api/health`、`/api/actuator/health` 状态码小于 400 时不输出访问日志。
- 业务异常通过 `PlatformException` 抛出，由 `PlatformExceptionHandler` 按 `ErrorCode` 映射状态码并输出 `ErrorMessageDto`（仅 `message`，`application/json`）；4xx 不额外记录 ERROR，5xx 与未预期异常记录带 `traceId`、`step`、`error` 的 ERROR 日志。
- `AuthWebFilter` 在令牌校验失败时直接写 `ErrorMessageDto`（`application/json`）：未登录 401 `未登录`、登录过期 403 `登录过期`、其他异常与 Redis 异常 500 `服务内部错误` 并记录 ERROR；`PlatformException` 的 4xx 不重复记录 ERROR。
- `IdempotencyWebFilter` 在 key 非法时写 400（`message=Idempotency-Key 非法`），同键不同请求体写 422（`message=幂等键已用于不同请求体`），Redis 读失败写 500（`message=服务内部错误`）并记录 ERROR，写缓存失败仅记录 ERROR；401 与 403 响应不写幂等缓存；全部错误响应为 `ErrorMessageDto`（`application/json`）。
- 错误归一化规则：`PlatformException` 保留原错误码；超时类异常（`ReadTimeoutException`、`TimeoutException`、类名含 `Timeout`）映射为可重试 `TIMEOUT`；其余映射为 `UPSTREAM_ERROR`；JSON-RPC 错误码 `-32700/-32600/-32602`→`INVALID_ARGUMENT`、`-32601`→`NOT_FOUND`、`-32603`→`INTERNAL`、其余→`UPSTREAM_ERROR`；全部归一化方法接收调用方 traceId，禁止内部随机生成。

## 8. 测试与门禁

- 测试文件：`architecture/ArchitectureTest`、`architecture/ErrorCodeContractTest`、`architecture/ToolCatalogContractTest`、`common/trace/TraceContextDtoTest`、`common/util/BcryptUtilTest`、`common/util/RespUtilTest`、`common/util/RedisUtilTest`、`common/serialization/JsonSerializerTest`、`feature/health/HealthControllerTest`、`feature/auth/AuthFlowIntegrationTest`、`feature/auth/JwtUtilTest`、`feature/auth/SessionServiceTest`、`feature/auth/AuthWebFilterTest`、`feature/auth/SessionControllerTest`、`feature/auth/PasswordResetServiceTest`、`feature/auth/PasswordResetControllerTest`、`feature/user/UserServiceTest`、`feature/user/UserControllerTest`、`feature/user/EmailCodeControllerTest`、`feature/email/EmailCodeServiceTest`、`feature/audit/AuditLogServiceTest`、`feature/audit/AuditPendingConsumerTest`、`feature/team/TeamServiceTest`、`feature/team/InviteServiceTest`、`feature/team/TeamControllerTest`、`feature/project/ProjectServiceTest`、`feature/project/ProjectControllerTest`、`logging/JsonLogLayoutTest`、`web/TraceContextWebFilterTest`、`web/PlatformExceptionHandlerTest`、`web/IdempotencyWebFilterTest`、`web/NotImplementedStubControllerTest`、`gateway/McpProxyControllerTest`、`gateway/McpProxyClientTest`、`gateway/LlmToolControllerTest`、`gateway/McpErrorNormalizerTest`（辅助类 `support/LogCapture`）。
- `ArchitectureTest#sqlWrappersUseLambdaAndNoStringSql` 门禁校验：生产代码禁止构造 `QueryWrapper`、`UpdateWrapper`，禁止调用 `Wrappers#query`、`Wrappers#update` 以及 `inSql`、`notInSql`、`apply`、`last`、`exists`、`notExists`、`having` 字符串 SQL 片段方法，命中即测试失败。
- 定向测试命令：

```bash
cd services/platform-java && ./gradlew spotlessCheck test --max-workers=1
cd services/platform-java && ./gradlew bootJar --max-workers=1
```

## 9. 变更注意事项

- 启动入口在 `SpringApplication.run` 之前调用 `LogLevelResolver.apply()`，`log4j2-spring.yaml` 只读取系统属性 `wcow.log.level`，不要在 YAML 中直接读取未规范化的环境变量。
- 修改 `contracts/mcp/tools/*.json` 后必须执行 `uv run --package wcow-repo-tools wcow-tools generate-stubs` 重新生成 `ToolCatalogGen.java`，并运行 `generate-stubs --check` 校验一致性。
- `ObjectMapper` 统一使用 `GatewayConfig` 提供、经 `JsonSerializer.defaultMapper()` 配置的唯一 Bean；JSON 读写经 `JsonSerializer` 门面，生产代码禁止自建 `JsonMapper`/`ObjectMapper`（`JwtUtil` 专用纯 `JsonMapper` 例外）。
- Redis 访问统一经 `common.util.RedisUtil`，生产代码禁止注入 `StringRedisTemplate` 等 Redis 客户端。
- `ProxyResult` 仅内部使用，不对外暴露；上游服务名白名单来自配置键，禁止拼接任意 URL。
- `TraceContextLog` 每次输出前后必须 put/clear `ThreadContext`；响应头 `X-Trace-Id`、`X-Trace-Step` 必须回写同值，HTTP 错误响应体仅 `message`、`traceId` 由 `X-Trace-Id` 响应头回写，MCP 错误 `ErrorDto.traceId` 必须与当前请求一致。
- PATCH 控制器必须声明 `consumes = "application/merge-patch+json"`；团队与项目详情 GET 必须返回弱 ETag 并支持 `If-None-Match` 304。
- 单字段 POST 请求统一使用 `application/x-www-form-urlencoded` 表单参数（`@RequestParam`）接收，不建请求 DTO；多字段请求体使用 JSON DTO。
- `NotImplementedStubController` 位于 `web` 包，只依赖 `common`；新增未实现接口时同步补充映射。
- Java 记录类名以 `Dto` 结尾，字符串去空白使用 `String#strip()`，字符串判空使用 `StringUtils`，禁止 `import static` 引入常量。
- 保持单一 `bootJar` 输出 `build/libs/platform-app.jar`；禁止引入 Spring MVC 依赖导致 Boot 退回 Servlet 栈。
- 控制器映射、`AuthPaths` 白名单与 `TraceContextWebFilter` 健康路径统一使用应用内路径（不含 `/api`）；`Location` 响应头显式拼接对外完整路径 `/api/...`。
- 改造的 Mapper 位于 `com.wcow.platform.feature..`，由 `MybatisPlusConfig` 的 `@MapperScan("com.wcow.platform.feature")` 统一扫描；分页使用 `PaginationInnerInterceptor(DbType.POSTGRE_SQL)`。
- SQL 编写约束：条件构造统一 `LambdaQueryWrapper`、`LambdaUpdateWrapper` 或 `Wrappers.lambdaQuery()`、`Wrappers.lambdaUpdate()` 并使用 `Entity::getXxx` 方法引用，禁止 `QueryWrapper`、`UpdateWrapper`、字符串列名、`Wrappers#query`、`Wrappers#update` 与字符串 SQL 片段方法，禁止 Service 拼接 SQL；子查询先以 Lambda 条件查询 id 集合再以 `in(SFunction, Collection)` 查询，集合为空直接返回空结果；排序统一 `orderBy(boolean, boolean, SFunction)`；Mapper 自定义 SQL 仅允许 `#{...}` 参数绑定，禁止 `${...}` 与字符串拼接，多表、聚合、子查询写入 Mapper 注解或 XML；由 `ArchitectureTest#sqlWrappersUseLambdaAndNoStringSql` 门禁强制。
- 所有控制器返回 `Mono<ResponseEntity<...>>`，阻塞的 JDBC / BCrypt / Redis 调用必须经 `RespUtil.call` / `RespUtil.run` 包装，`feature..` 禁止直接调用 `Mono.fromCallable` 与 `Mono.fromRunnable`（由 ArchUnit 规则 11 强制）；响应组装统一使用 `RespUtil.ok` / `created` / `createdWithBody` / `noContent` / `fail`，新增接口按「查询 200 带响应体、创建 201 + `Location` 无响应体（`createSession` 带响应体例外）、动作类 POST `createRegistrationEmailCode`/`createPasswordResetEmailCode`/`createPasswordReset` 返回 204、更新与删除 204 无响应体、错误仅 `message`」规则实现。
- DTO 中 Long 字段一律在 Java 端转字符串；全局 `ObjectMapper` 经 `JsonSerializer` 统一配置（Long 与 long 输出为字符串），JWT 载荷使用专用 `JsonMapper` 保持数值格式。
- JWT 密钥必须通过 `infra/secrets/jwt.env` 注入，禁止写入 `infra/compose/.env-*` 或提交到仓库；密钥少于 32 字节时应用启动失败。
- SMTP 配置经 `MAIL_*` 环境变量注入；`MAIL_HOST` 为空时启动不失败、发信返回 502 `UPSTREAM_ERROR`，配置 host 后启动强校验端口、用户名、密码与发件人；真实密码禁止写入仓库。
- 审计消费者 `AuditPendingConsumer` 由 `SchedulingConfig` 的 `@EnableScheduling` 驱动，每 5 秒消费 `wcow:audit:pending`；`AuditLogEntity.detail` 必须保留 `AuditDetailTypeHandler` 以 jsonb 写入。
- 状态码语义固定：401 仅用于未登录（未携带 accessToken 或解析失败，`message=未登录`），403 仅用于登录过期（accessToken 解析成功但 JWT 过期或会话版本失效，`message=登录过期`），两者不得用于密码错误、权限不足、控制器上下文缺失等场景；生产代码禁止使用 `HttpStatus.UNAUTHORIZED`、`HttpStatus.FORBIDDEN`、`HttpStatusCode.valueOf(401)`、`HttpStatusCode.valueOf(403)`，由 `ErrorCodeContractTest#authCodesAreOnlyReferencedByAuthFlow` 门禁强制。
- 修改后执行 `spotlessCheck`。

## 10. 关联文档

- [AGENTS.md](../../AGENTS.md)
- [docs/project-structure-spec.md](../project-structure-spec.md)
- [docs/logging-spec.md](../logging-spec.md)
- [docs/contract-spec.md](../contract-spec.md)
- [docs/redis-key-spec.md](../redis-key-spec.md)
- 契约：`contracts/common/error.schema.json`、`contracts/common/error-message.schema.json`、`contracts/common/log.schema.json`、`contracts/mcp/tool.schema.json`、`contracts/mcp/tools/*.json`、`contracts/http/openapi.yaml`
