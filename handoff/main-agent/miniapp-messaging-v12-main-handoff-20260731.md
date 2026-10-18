# 卓羽项目协同小程序 V1.2.0 消息同步 Main 交接

## 结论

`BASE-0 -> MAIN-CONTRACT -> MAIN-GATEWAY / MAIN-INBOX -> MAIN-OUTBOX -> MAIN-WECHAT -> MAIN-18184`
已在候选主线完成，结论为 `GO_FOR_MINIAPP_CONTRACT_SYNC`。

本结论仅允许小程序同步契约并继续候选开发，不授权正式数据库迁移、正式
`8080` 切换、微信审核或员工发布。

## 基线与提交

- 执行基线：`d0d35430f90aedfb320a3b0e198fb02f74cd055a`
- 契约提交：`bf2e4eba`
- 移动安全网关与跨项目收件箱：`f36b80b5`
- 事务发件箱与 V78：`b846da0c`
- 微信订阅投递：`47c03abf`
- 一对一会话 @我的修复：`df6701fa`
- 通知配置状态修复：`82204ef1`
- 18184 隔离门禁：`fee63a63`
- 运行态 OpenAPI 生成契约门禁：`fddc6cc7`

小程序只允许同步 `bf2e4eba` 中的共享契约，不应摘取 V78、Worker 或整个
main 历史。

## 迁移

新增：

- `V78__mobile_messaging_notification_outbox.sql`

内容：

- 微信服务端身份绑定的加密 subject 字段。
- 移动通知偏好。
- 消息通知事务发件箱。
- 消息到通知的幂等来源记录。

发件箱不保存正文、手机号、openid、token、secret、NAS/MinIO 定位。
项目讨论普通消息不入通知；同项目同一会话的一对一普通消息在 60 秒内合并；
`@我`单独记录且优先级更高。

V78 SHA-256：
`97b14a9025b01e479a11118cb31a8f9fbcf49d7d44729352bccc3f627371acaf`

## API

跨项目：

- `GET /api/mobile/v1/messaging/inbox`
- `GET /api/mobile/v1/messaging/unread-summary`
- `GET /api/mobile/v1/messaging/mentions/me`
- `GET /api/mobile/v1/messaging/notification-preference`
- `PUT /api/mobile/v1/messaging/notification-preference`

项目锁定：

- `GET /api/mobile/v1/projects/{projectId}/conversations`
- `POST /api/mobile/v1/projects/{projectId}/direct-conversations`
- `GET /api/mobile/v1/projects/{projectId}/conversations/{conversationId}/messages`
- `POST /api/mobile/v1/projects/{projectId}/conversations/{conversationId}/messages`
- `PUT /api/mobile/v1/projects/{projectId}/conversations/{conversationId}/read-position`
- `GET /api/mobile/v1/projects/{projectId}/mention-candidates`

响应统一 `Cache-Control: no-store`。公开标识、序列和游标保持 opaque/string，
不返回数据库主键或底层存储定位。

## DTO 与错误码

共享 DTO：

- `MobileMessagingProjectSummary`
- `MobileMessagingInboxItem`
- `MobileMessagingInboxResponse`
- `MobileMessagingProjectUnreadSummary`
- `MobileMessagingUnreadSummaryResponse`
- `MobileMessagingMentionItem`
- `MobileMessagingMentionPage`
- `MobileMessagingNotificationPreferenceRequest`
- `MobileMessagingNotificationStatus`

通知状态：

- `DISABLED`
- `NOT_BOUND`
- `READY`
- `UNAVAILABLE`

稳定错误码：

- `MOBILE_MESSAGING_SESSION_EXPIRED`
- `MOBILE_MESSAGING_ACCOUNT_DISABLED`
- `MOBILE_MESSAGING_PROJECT_ACCESS_REVOKED`
- `MOBILE_MESSAGING_PROJECT_INACTIVE`
- `MOBILE_MESSAGING_VIEW_FORBIDDEN`
- `MOBILE_MESSAGING_SEND_FORBIDDEN`
- `MOBILE_MESSAGING_CONVERSATION_UNAVAILABLE`
- `MOBILE_MESSAGING_MEMBER_UNAVAILABLE`
- `MOBILE_MESSAGING_RATE_LIMITED`
- `MOBILE_MESSAGING_IDEMPOTENCY_CONFLICT`
- `MOBILE_MESSAGING_CURSOR_INVALID`
- `MOBILE_MESSAGING_NOTIFICATION_UNAVAILABLE`

## 安全边界

- 小程序只使用移动 Bearer 会话，不接受 Web workspace Cookie/Header。
- 每次请求重查 DataHub 账号、authVersion、项目授权、协同成员和
  `CHAT:VIEW:PROJECT` / `CHAT:SEND:PROJECT`。
- 会话、成员、消息和游标均复核项目归属。
- 一对一仅双方可见，第三人关闭失败。
- 消息、项目审计和通知发件箱同一事务。
- 投递前再次复核收件人、项目、会话、成员 episode 和授权。
- 通知失败不回滚消息。
- 微信模板只包含项目、发送人、类型和时间，不包含正文。
- 模板或订阅配置缺失时聊天保持可用，通知状态明确为 `UNAVAILABLE`。
- 通知 Worker 默认关闭。

## 验证

- 后端 `clean package`：`1229` tests，`0` failures，`0` errors，
  `42` conditional skips。
- 共享契约：`29/29`。
- TypeScript typecheck：通过。
- 运行态 OpenAPI 与生成 TypeScript：一致。
- MySQL 8.4：
  - fresh `V1 -> V78`：通过。
  - `V77 -> V78`：通过。
  - 并发发件箱、单赢家、撤权关闭：`4/4`。
- 18184 隔离专项：`PASS=17 FAIL=0`。
  - 两项目、多角色与跨项目收件箱。
  - 项目讨论、一对一、@我、历史、已读、幂等、限流。
  - 一对一第三人拒绝、跨项目拒绝、撤权后旧会话失效。
  - 100 个会话的服务端跨项目增量读取。
  - 60 秒合并、@优先和敏感日志扫描。
- 统一候选 JAR SHA-256：
  `3cbc94d0369e633c6deafbf5b3cb0d7c887e022ebff73451e2f9b17229cf57f6`

## 正式环境

隔离测试前后正式环境保持：

- 正式 `8080`：健康 `UP`。
- 正式 PID：`51234`。
- 正式 JAR SHA-256：
  `012d1fb6ba587151f55b63e6493224f9980e7896251e03df6e5f5a2fe65c58d3`
- 正式 Flyway：`V77`，失败数 `0`。

未切换正式 JAR，未执行 V78，未修改正式数据库、MinIO、对象化队列或线上
小程序。

## 后续门禁

1. 小程序同步 `bf2e4eba` 的共享契约并实现页面和状态管理。
2. 在小程序候选完成真实微信订阅授权与两项目消息验收。
3. 由用户另行批准正式 V78 和统一 JAR 发布。
4. 正式发布后仍需小范围灰度，再决定是否开启通知 Worker。
