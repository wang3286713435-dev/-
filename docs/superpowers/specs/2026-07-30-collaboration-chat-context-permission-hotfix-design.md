# Collaboration 消息入口权限投影热修设计

日期：2026-07-30
状态：已正式发布（`main@6b7d434d`，2026-07-30）
分支：`codex/collab-chat-context-hotfix`

## 1. 问题与根因

Gate B 已正式发布项目讨论、一对一对话、`@` 提及、未读和已读能力，消息总开关也已开启。正式页面仍看不到“消息”，原因不是功能缺失，而是同一次页面请求使用了两套不同的权限来源：

- 消息 API 使用 DataHub 中央项目权限 `core_role_permissions`，正式内部角色已获得 `CHAT:VIEW:PROJECT`、`CHAT:SEND:PROJECT`、`CHAT:MENTION:PROJECT`。
- Collaboration `/context` 响应仍从 `collab_member_roles → collab_role_permissions` 生成页面权限。
- 正式 `collab_role_permissions` 没有 CHAT 权限，因此页面隐藏“消息”，直接访问消息页也会被前端判定为未开通。

这是权限投影缺陷。中央权限已经正确，不能通过再复制一份 Collaboration CHAT 权限来掩盖问题。

## 2. 目标

让 Collaboration 项目上下文中的 CHAT 权限与消息 API 使用同一套 DataHub 中央权限裁决，使所有当前有效且具备中央聊天权限的内部项目员工能够：

- 看见项目导航中的“消息”。
- 进入项目讨论。
- 发起和参与属于自己的项目内一对一对话。
- 在项目讨论中使用 `@` 提及。
- 在中央权限被撤销后立即失去对应页面动作和 API 能力。

## 3. 非目标

本热修不做以下改动：

- 不向 `collab_role_permissions` 写入或回填 CHAT 权限。
- 不重构文件、BIM、团队等其他权限来源。
- 不改变私聊参与者隔离；管理员仍不能查看其他员工之间的私聊。
- 不开放外部成员、Viewer、BIM-LW、Gate C、模型上传或文件同步功能。
- 不修改 MinIO、NAS、对象化队列和消息台账结构。
- 不新增 Flyway 迁移。

## 4. 方案

### 4.1 单一 CHAT 权限来源

正常活动项目的 `/api/collaboration/projects/{projectId}/context` 继续保留现有 Collaboration 本地权限，用于尚未统一的文件、BIM 和团队页面；但在构造最终 `permissions` 前：

1. 移除本地结果中的全部 `CHAT:*` 项。
2. 对当前内部员工调用 `ProjectAuthorizationApplicationService.listEffectivePermissions(userId, projectId)`。
3. 仅投影中央权限中的三个 CHAT 权限，并展开为前端已经使用的 `MODULE:ACTION:SCOPE` 字符串。
4. 去重并保持稳定顺序。

这是一层只读“翻译”，不落新表。中央权限变化后，下一次请求 `/context` 就会返回最新结果。

### 4.2 成员与项目边界

- 仅对仍为有效公司账号、有效项目成员且 `member_type=INTERNAL` 的上下文投影中央 CHAT 权限。
- 外部成员保持现有逻辑，不因本热修获得 CHAT 权限。
- 项目、成员、账号或角色撤销仍由现有服务器校验立即拒绝。
- 正常活动项目没有 `CHAT:VIEW` 时，页面继续隐藏消息入口。
- 归档项目保留既有历史消息只读特例，只返回 `CHAT:VIEW:PROJECT`，不返回 SEND 或 MENTION。

### 4.3 前端

前端不改变权限判断，也不硬编码“所有人都显示”。它继续以 `/context.permissions` 为准：

- `CHAT:VIEW:PROJECT` 控制消息入口和页面读取。
- `CHAT:SEND:PROJECT` 控制发送与发起一对一。
- `CHAT:MENTION:PROJECT` 控制项目讨论中的 `@`。

这样页面显示与后端 API 裁决使用同一中央事实。

## 5. 错误与安全处理

- 中央权限查询失败时 `/context` 失败关闭，不能假定有权。
- 不把项目 ID、成员 ID、角色或权限值从前端请求中当作授权依据。
- 不扩大超级管理员以外任何角色；权限必须来自服务器实时结果。
- 不改变消息 API 的参与者过滤、项目隔离、幂等、限流、审计和撤权 episode。
- 日志和响应不得包含 Cookie、会话令牌、数据库连接、消息游标密钥或底层主键。

## 6. 测试设计

严格按红—绿—重构执行，至少覆盖：

1. 有中央 CHAT VIEW/SEND/MENTION 的内部员工，`/context` 返回三项权限。
2. 中央撤销 CHAT 后，`/context` 立即不再返回对应权限。
3. Collaboration 本地存在陈旧 CHAT 权限而中央没有时，不能误放行。
4. 外部成员不因中央模板回填而获得聊天权限。
5. 归档项目只返回 VIEW，不返回 SEND/MENTION。
6. 前端使用真实 context DTO 时显示“消息”，缺少 VIEW 时隐藏并禁止直达初始化。
7. 真实 MySQL 候选中完成：HOME 进入 → context 含 CHAT → 消息页 → 项目讨论 → 一对一 → `@` → 撤权后 403/入口消失。
8. 未登录、跨项目、停用账号、撤销成员继续返回 401/403/404 的既有安全边界。

## 7. 候选与正式发布

### 7.1 当前基线

设计时主线：`08695a2ce47576ae320a655dd6c529d406a8708f`。
设计时正式数据库：Flyway `V77`，失败迁移 `0`。
设计时正式后端：PID `3421`，健康 `UP`。

上述指纹在发布前必须重新核对，不能直接当成未来发布证据。

### 7.2 候选门禁

- 后端聚焦测试、完整 reactor 和 clean package 全部通过。
- Collaboration 前端测试和生产构建通过。
- 使用固定隔离数据库和 `18184` 运行当前统一 JAR。
- 真实 `/context → 页面导航 → 消息 API` 联动通过。
- 候选日志无 5xx、凭据和项目串线。

### 7.3 正式切换

- 正式切换前重新确认 main、Flyway、PID/JAR、队列和功能开关。
- 备份当前 V77 不可变 JAR、LaunchAgent 和相关配置哈希。
- 本热修无数据库迁移，只替换统一 JAR；正式数据库保持 V77。
- 切换后要求 LaunchAgent managed PID 等于 8080 listener PID，健康为 `UP`。
- 使用受控内部账号验证一个项目讨论、一条一对一消息和一次 `@`，随后清理验收会话。

### 7.4 回滚

- 独立回滚脚本恢复上一份 V77 JAR 和 LaunchAgent。
- 回滚不删除消息或权限数据。
- 若 context 权限、消息 API、健康检查、正式日志或跨项目边界任一失败，立即回滚。

## 8. 验收结论标准

只有同时满足以下条件，才能标记 `RELEASED_HOTFIX`：

- 正式内部员工能看见并进入“消息”。
- 项目讨论、一对一和 `@` 在真实页面中成功。
- 撤权后页面和 API 均立即失效。
- 外部成员、跨项目和非参与者仍被拒绝。
- 正式 PID/JAR、健康、Flyway、回滚入口和未改动范围都有可复核证据。
