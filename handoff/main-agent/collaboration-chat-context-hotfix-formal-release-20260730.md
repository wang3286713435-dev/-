# Collaboration 消息入口权限投影热修正式发布报告

日期：2026-07-30
状态：`RELEASED`
正式源码：`6b7d434d548aed7ca5c448bf4d4dfdcde210aa14`
发布目录：`/Users/vc/.zhuoyu-delivery/releases/collab-chat-context-v77-20260730-132758`

## 1. 修复结果

Gate B 的项目讨论、一对一对话和 `@` 提及此前已经存在，页面入口缺失的根因是 `/api/collaboration/projects/{projectId}/context` 仍读取 Collaboration 本地旧权限表，而消息 API 读取 DataHub 中央项目权限。

本次热修改为：

- 本地旧权限中的所有 `CHAT:*` 一律不进入项目上下文。
- 仅对消息开关已开启的内部项目员工，实时读取中央项目权限。
- 只投影 `CHAT:VIEW:PROJECT`、`CHAT:SEND:PROJECT`、`CHAT:MENTION:PROJECT` 三项白名单权限。
- 外部成员、关闭消息开关、非项目范围授权均保持拒绝。
- 每次请求重新校验；中央权限撤销后，旧 workspace 与新登录会话都会立即失去聊天能力。
- FILE、BIM、TEAM 权限逻辑未改变。

此次没有新增或修改数据库迁移，没有回填第二套 CHAT 权限，也没有修改 Collab 静态前端、MySQL 数据、MinIO、NAS 或对象化队列。

## 2. 自动化与独立审查

- canonical main 干净构建：1,188 项；实际执行 1,150 项通过，失败 0、错误 0；38 项外部环境条件测试跳过。
- `CollaborationApplicationServiceTest`：64/64。
- Collaboration 前端：346/346，生产构建通过；本次未改静态前端。
- 隔离候选端到端：7 个阶段全部通过。
  - context 正确返回中央 CHAT 三项权限。
  - 项目讨论读写与提及候选正常。
  - 撤权后，撤权前签发的旧 workspace 和新登录会话均不再返回 CHAT。
  - 撤权后消息列表、消息读取、发送和提及候选全部为 403。
  - 恢复权限后功能恢复，撤权期间的拒绝消息未写入。
- 候选日志：错误模式 0，候选随机密码、Cookie、CSRF、数据库及会话密钥命中 0。
- 独立代码审查：P0=0、P1=0；未发现跨项目、外部成员或 FILE/BIM/TEAM 回归。

候选 JAR SHA-256：

`012d1fb6ba587151f55b63e6493224f9980e7896251e03df6e5f5a2fe65c58d3`

迁移目录哈希保持：

`7179af9402b7e2800a84579c29da2e1ce6a321fca3996411d9eda9f1b25c6f8d`

## 3. 正式切换

- 切换前 managed/listener PID：`25143`。
- 切换前 JAR SHA-256：`258da7666dc5d185b9696fec480ecdabd9ba59ab066b82075214dbd1a6bfb6da`。
- 切换后 managed/listener PID：`51234`，两者相等。
- 切换后 JAR SHA-256：`012d1fb6ba587151f55b63e6493224f9980e7896251e03df6e5f5a2fe65c58d3`。
- 健康状态：`UP`。
- Flyway：`V77 / success=74 / failure=0`，发布前后不变。
- 对象化 Autopilot：`RUNNING`，活动任务 0、运行条目 0。
- DataHub 公网页面：HTTP 200。
- Collab 公网页面：HTTP 200。
- Collab 正式静态包包含“项目讨论”“一对一”和提及候选界面。
- 未登录 context 与消息 API：HTTP 401，未发生匿名放行。
- 正式库中存在 680 组中央项目 CHAT 授权、10 个当前活跃内部协同成员；新运行代码按请求实时裁决这些授权。
- 新进程启动后的日志：ERROR/Exception/HTTP 5xx 模式 0；唯一 `token` 文本是已禁用过滤器的类名，不含令牌值。

正式烟测没有自动提交员工生产密码，也没有发送正式项目消息；完整员工 CHAT 投影已经由同一 JAR 在隔离 V77 MySQL 中完成真实登录、进入项目、读写、撤权和恢复闭环。员工端仍应在实际账号刷新后做一次可见性确认。

## 4. 回滚

回滚入口：

`/Users/vc/.zhuoyu-delivery/releases/collab-chat-context-v77-20260730-132758/rollback.sh`

回滚脚本 SHA-256：

`2c483849840f257c4dbc9e3441da8fba14ad16974e0097c423d9a5415fadcf3a`

回滚目标固定为切换前不可变 V77 JAR：

`258da7666dc5d185b9696fec480ecdabd9ba59ab066b82075214dbd1a6bfb6da`

回滚只恢复 JAR 与 LaunchAgent，并要求 Flyway 仍为 V77；不降库、不删除消息、不修改 MinIO/NAS 或 Worker 队列。

## 5. 隔离资源清理

- 候选端口 `18184` 已释放。
- 隔离 MySQL 端口 `13326` 已释放。
- 专用 Docker 容器与隔离数据库已销毁。
- 随机候选凭据、数据库密码和会话密钥所在目录已移入本机废纸篓，不进入仓库或发布包。
