# DataHub 统一高速下载、COS 智能缓存与安全分享实施计划

日期：2026-08-11

批次：`FILE-DELIVERY-1`

状态：书面规格已确认，待按本计划实施、隔离验收和受控发布

设计提交：`2eebcb8d`

设计文档：`docs/superpowers/specs/2026-08-11-datahub-high-speed-download-secure-share-design.md`

流程说明：当前环境没有 `writing-plans` 技能，本文件按仓库现有实施计划格式提供等价的任务、依赖、文件所有权和测试门禁。

## 一、交付目标

本计划分三阶段交付：

1. main 建设 DataHub 统一高速下载与安全分享后端，包含私有 COS、200GiB 智能缓存、提取码分享、公开下载会话、通知和审计。
2. 小程序接入极速分享链接、真实缓存进度、小文件原文件发送复用和启动页居中修复。
3. DataHub Web 接入高速下载、创建分享、任务进度与分享管理；协同 Web 作为后续消费端复用相同接口。

第一个可发布闭环为：

```text
小程序选择真实对象化文件
→ 服务端固定项目、文件、版本和 checksum
→ 首次分片缓存到私有 COS
→ 小程序收到完成通知
→ 创建提取码分享
→ 外部接收人无账号输入提取码
→ COS 直接完整下载或 Range 续传
```

## 二、已核对的当前基线

### 2.1 main

- 2026-08-11 审计时 main 为 `d837bc40`，最新 Flyway 为 V90。
- main 工作区存在并行测试报告、临时目录和其他未提交文件；实现不得在该脏现场直接批量暂存。
- DataHub 已有统一文件查询、固定版本读取、精确对象授权、Range 读取和可恢复上传底座。
- `AssetApplicationService` 已包含 `cloudCacheHit`、`CLOUD_CACHE_DOWNLOAD` 和远程下载配置字段，但正式逻辑仍固定使用 `CloudCacheLink.miss()`。
- 旧远程缓存路径只按 `fileId` 和扩展名组织，并使用旧签名方式；不得直接启用。
- DataHub 文件管理器已经能根据 `cloudCacheHit` 显示“高速下载”，可以复用交互入口，但需要新的权威状态。

### 2.2 小程序

- 当前小程序分支基线为 `9ff73993`；设计提交后 HEAD 为 `2eebcb8d`。
- 小程序已有统一文件树、文件详情、预览/下载票据、微信原文件发送、真实移动会话和项目隔离。
- 当前分享必须先完整下载到微信临时目录，再调用 `shareFileMessage`。
- 当前启动页进度条宽度固定为 `320rpx`，但 Logo 与进度条没有共同的居中容器。
- main 主仓不直接维护小程序产品源码，因此共享契约必须以窄提交回流，不能合并整段 main 历史。

开始开发前必须重新记录 main SHA、最新 Flyway 和正式运行态；以上基线只是计划编制时的证据，不替代实施时复核。

## 三、文件所有权与保护边界

| 所有者 | 允许修改 | 禁止混入 |
|---|---|---|
| `MAIN_SHARED_OWNER` | `backend/delivery-shared/**`、`packages/platform-contracts/**`、共享 OpenAPI | 小程序页面、正式发布脚本的未授权修改 |
| `MAIN_FILE_DELIVERY_OWNER` | `backend/delivery-data-steward/**`、相应 Flyway、COS 配置与隔离脚本 | Collab 业务表、BIM Worker、无关存储治理 |
| `MAIN_MOBILE_FACADE_OWNER` | `backend/delivery-mobile/**` 的文件交付门面 | 小程序 UI、微信正式上传 |
| `MAIN_DATAHUB_UI_OWNER` | `frontend/**` 的高速下载和分享页面 | 小程序源代码 |
| `MINIAPP_OWNER` | `miniapp/**`，以及 main 明确允许同步的契约窄提交 | Flyway、`SecurityConfig`、StorageService、正式配置 |
| `MAIN_RELEASE_OWNER` | 统一 JAR、数据库迁移、COS 生产配置、DataHub 静态包和回滚 | 未验收候选、整个小程序历史 |

通用保护规则：

- 不使用 `git add -A`；只精确暂存本批文件。
- 不修改正式 8080、正式数据库、正式 MinIO、对象化 Worker 或公网配置，直到独立验收通过并获得发布授权。
- COS SecretKey、提取码、签名 URL 和测试账号不得写入 Git、日志或聊天。
- Flyway 由 main 在开工时选择“高于当前最大版本的下一个空闲编号”；不得在小程序分支预占固定版本号。
- 第一阶段不启用 CDN，不将 COS 作为文件主存储。

## 四、任务依赖图

```mermaid
flowchart LR
    GATE["GATE-0 基线与编号门禁"] --> CONTRACT["CONTRACT-0 共享契约"]
    GATE --> DB["DB-0 文件交付台账"]
    CONTRACT --> COS["COS-0 私有缓存端口"]
    DB --> COS
    COS --> CACHE["CACHE-0 缓存协调与 Worker"]
    CACHE --> QUOTA["QUOTA-0 配额与热度淘汰"]
    CACHE --> SHARE["SHARE-0 分享管理"]
    SHARE --> PUBLIC["PUBLIC-0 提取页与下载会话"]
    SHARE --> NOTIFY["NOTIFY-0 通知与审计"]
    CONTRACT --> MOBILE_FACADE["MOBILE-FACADE-0 移动门面"]
    CACHE --> MOBILE_FACADE
    SHARE --> MOBILE_FACADE
    MOBILE_FACADE --> MINI["MINI-0 小程序交互"]
    CONTRACT --> DATAHUB["DATAHUB-0 Web 接入"]
    CACHE --> DATAHUB
    SHARE --> DATAHUB
    QUOTA --> QA["QA-0 隔离与真实性能验收"]
    PUBLIC --> QA
    NOTIFY --> QA
    MINI --> QA
    DATAHUB --> QA
    QA --> REL["REL-0 受控发布"]
```

## 五、main 共享后端任务

### GATE-0 基线、迁移编号与旧占位清理门禁

责任：`MAIN_SHARED_OWNER`、`MAIN_FILE_DELIVERY_OWNER`

1. 从最新干净 main 建立独立候选工作树，保存 main 原有未提交现场。
2. 记录 main SHA、最大 Flyway、正式 JAR/8080/Flyway/Worker 指纹。
3. 将设计和实施计划以文档窄提交纳入 main。
4. 为文件交付迁移分配当前下一个空闲版本；计划编制时 V90 已占用，因此不得使用 V90 或更早编号。
5. 为以下共享文件指定唯一 Owner：Flyway、`SecurityConfig`、`AssetApplicationService`、`StorageService`、平台契约生成物。
6. 为旧 `delivery.remote-download.*` 配置和 `resolveCloudCacheLink` 制定迁移方式：新逻辑就绪前保持关闭；新模块通过后移除旧 MD5/按 fileId 路径或明确标记废弃，不允许两套签名同时生效。

验收：工作树边界清晰；迁移无冲突；旧远程缓存不会被误启用；正式环境无变化。

### CONTRACT-0 共享 DTO、状态和路由

责任：`MAIN_SHARED_OWNER`

建议新增：

- `backend/delivery-shared/src/main/java/com/zhuoyu/delivery/shared/contract/filedelivery/FileDeliveryDtos.java`
- `backend/delivery-shared/src/main/java/com/zhuoyu/delivery/shared/contract/filedelivery/FileDeliveryStatus.java`
- `backend/delivery-app/src/main/java/com/zhuoyu/delivery/FileDeliveryContractOpenApiConfiguration.java`
- `packages/platform-contracts/src/generated/file-delivery-contracts.ts`
- 对应生成、漂移检测和契约测试。

冻结以下概念：

- `DeliveryPreparation`：缓存任务、状态、字节进度、是否命中和稳定错误码。
- `ShareGrant`：分享 ID、文件展示信息、有效期、次数、状态和缓存状态。
- `ShareCreateRequest`：固定版本、有效期天数、最大下载次数。
- `ShareAccessSession`：提取码验证后的短时会话。
- `ShareDownloadSession`：计数结果、短时下载地址和到期时间。
- `CacheUsageSummary`：200GiB 上限、已用、受保护、可淘汰和排队字节。

状态枚举必须与规格一致；客户端不得解析任意后端文案推断状态。

建议语义路由：

- DataHub 登录态：`/api/data-steward/file-delivery/**`
- 移动会话：`/api/mobile/v1/projects/{projectId}/files-v2/**`
- 外部无账号：`/api/public/file-shares/**`
- 分享页面：`https://download.zhuoyusmart.top/s/{opaqueToken}`

路由的最终路径由 main 契约测试冻结，但三类身份必须分开，不能让移动 token 直接冒充 DataHub JWT，也不能让公开提取页进入登录态接口。

验收：Java DTO、OpenAPI、TypeScript 生成物和三端路径测试一致；main 返回一个只含共享契约及生成物的窄提交供小程序同步。

### DB-0 文件交付、缓存和分享台账

责任：`MAIN_FILE_DELIVERY_OWNER`

在 main 分配的一个或多个连续迁移中建立：

- `data_file_delivery_cache_entries`
- `data_file_delivery_cache_attempts`
- `data_file_delivery_cache_parts`
- `data_file_share_grants`
- `data_file_share_access_sessions`
- `data_file_share_download_sessions`
- `data_file_delivery_usage_daily`

关键约束：

- 缓存唯一键包含 `project_id + file_id + revision_id + checksum`，首版禁止跨项目去重。
- 分享记录必须引用固定缓存身份，不能只引用 fileId。
- 明文提取码和明文公开 token 不得落库，只保存带服务器秘密盐值的摘要。
- 状态、字节数、次数和 row version 使用数据库约束防止负值、超额和并发覆盖。
- 一个有效缓存目标只能有一个当前上传 Attempt；历史 Attempt 不覆盖。
- 下载会话拥有唯一计数键，Range 请求不得重复扣次数。
- 所有记录带软删除、创建/更新时间和必要审计关联。

测试：fresh 空库升级、当前正式结构快照升级、重复迁移、并发建缓存、并发扣次数、越界值、回滚前置检查。

### COS-0 私有 COS 端口与配置

责任：`MAIN_FILE_DELIVERY_OWNER`

建议新增包：

`backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/filedelivery/`

核心文件：

- `FileDeliveryProperties.java`
- `CloudCacheGateway.java`
- `TencentCosCacheGateway.java`
- `DisabledCloudCacheGateway.java`
- `CloudCacheObjectKey.java`
- `CloudCacheSignedUrlPolicy.java`

实施要求：

1. main 评审并固定腾讯官方 COS Java SDK 版本，依赖只放在 Data Steward 模块。
2. Bucket 必须私有，启用服务端加密，禁止公共 ACL。
3. SecretId/SecretKey、Region、Bucket 和摘要盐值只从本机/服务端私密配置读取。
4. 配置缺失时模块关闭式返回 `COS_TEMPORARILY_UNAVAILABLE`，不阻止整个 DataHub 启动。
5. 提供分片创建、上传分片、查询已上传分片、完成、终止、HEAD 校验、删除和五分钟签名 URL 能力。
6. 对象键不包含原始项目名、员工名、手机号或原始目录路径。
7. 单元测试使用内存 Fake；隔离验收使用专用测试 Bucket，不使用正式 Bucket。

### CACHE-0 缓存协调器和可恢复上传 Worker

责任：`MAIN_FILE_DELIVERY_OWNER`

建议新增：

- `FileDeliveryCacheRepository.java`
- `FileDeliveryCacheCoordinator.java`
- `FileDeliveryCacheWorker.java`
- `FileDeliveryCacheAttemptService.java`
- `FileDeliverySourceGrantService.java`

实施顺序：

1. 先写失败测试，冻结唯一缓存身份和并发幂等。
2. 使用现有 `CanonicalExactSourceGrantService` 与 `ObjectificationReadPort` 固定项目、文件、版本、对象版本、大小和 checksum。
3. NAS_ONLY 关闭式返回 `SOURCE_NOT_OBJECTIFIED`，不直接读取 NAS 上传 COS。
4. 事务内预约空间并创建或复用唯一缓存任务。
5. Worker 按固定 part size 调用 `openRange`，保存 COS uploadId、partNumber、ETag 和已上传字节。
6. 中断重启后从 COS 与数据库共同确认已完成分片，避免重复上传。
7. 完成后 HEAD 校验大小，再以源 SHA-256 校验固定内容；不一致标记失败并删除云端对象。
8. READY 前再次验证源记录没有回收、删除、替换或失效。
9. 传输异常有限重试；权限、版本、checksum 和业务状态错误不重试。

不得把新协调逻辑继续塞进已经过大的 `AssetApplicationService`；该类只调用新的门面并映射现有 DataHub DTO。

### QUOTA-0 200GiB 配额、热度和淘汰

责任：`MAIN_FILE_DELIVERY_OWNER`

建议新增：

- `FileDeliveryQuotaService.java`
- `FileDeliveryEvictionService.java`
- `FileDeliveryEvictionScheduler.java`
- `CosAccessLogReconciliationService.java`

规则：

- 200GiB 是物理缓存硬上限；创建任务前按源大小预约。
- 180GiB 触发清理，清理目标为约 160GiB。
- UPLOADING、VERIFYING 和被有效分享引用的缓存不可淘汰。
- 全部受保护时新任务进入 `CACHE_QUOTA_WAITING`。
- 淘汰顺序严格按设计规格执行。
- 热度不能用“创建链接次数”代替。启用 COS 访问日志到独立日志前缀/日志 Bucket，异步读取成功 GET/Range 的对象、状态和传输字节，更新实际使用热度与日用量。
- 访问日志存在延迟时，活跃分享引用负责保护缓存；不得因日志尚未到达提前清理。
- 配置 COS 生命周期一天后终止孤立分片，但应用仍负责精确配额与引用保护。

测试覆盖并发预约、超限回滚、受保护对象、淘汰排序、延迟访问日志、重复日志幂等和对象删除失败重试。

### SHARE-0 登录态分享管理

责任：`MAIN_FILE_DELIVERY_OWNER`

建议新增：

- `FileShareApplicationService.java`
- `FileShareRepository.java`
- `FileShareCodeHasher.java`
- `FileShareAuditService.java`
- `FileDeliveryController.java`

规则：

1. 创建分享时逐次检查账号、项目访问、`DATA_STEWARD_FILE_DOWNLOAD`、文件生命周期和固定版本。
2. 随机生成六位提取码，只在创建响应中返回一次明文。
3. 默认 3 天、10 次；只接受规格中的离散选项。
4. 缓存未 READY 时先返回准备任务，不生成可对外下载的 ACTIVE 分享。
5. 创建人、项目负责人和超级管理员按规格拥有撤销能力。
6. 续期不能超过创建时起 30 天。
7. 同一幂等键不得生成重复分享或重复缓存任务。
8. 分享展示不返回项目目录、存储路径、对象键或成员信息。

### PUBLIC-0 公开提取页和下载会话

责任：`MAIN_FILE_DELIVERY_OWNER`、`MAIN_DATAHUB_UI_OWNER`

建议新增：

- `PublicFileShareController.java`
- `FileShareAccessSessionService.java`
- `FileShareRateLimitService.java`
- `frontend/src/modules/data-steward/pages/PublicFileSharePage.vue`
- 公共路由与独立无登录布局。

数据流：

1. `GET /s/{token}` 只加载静态页面，不把 token 写入日志正文或第三方分析。
2. 页面读取脱敏摘要并提交提取码。
3. 服务端五次错误冻结十分钟，并执行 IP/设备速率限制。
4. 正确提取码生成短时 access session。
5. access session 创建或复用一个已计数的 download session。
6. 服务端重新检查分享、源文件、项目、创建人和 COS 对象，再返回五分钟签名 URL。
7. 浏览器直接从 COS 下载；续传需要重新取得地址，但同一 download session 不重复计数。

`SecurityConfig` 只能精确放行公开摘要、提取码验证和下载会话路由；DataHub 管理接口不得 permitAll。

公开页面必须设置 `Cache-Control: no-store`、`Referrer-Policy: no-referrer` 和收紧的 CSP，不加载第三方统计脚本。Nginx 对 `/s/` 和公开会话接口使用不记录 token、提取码和签名查询串的独立日志格式。

### NOTIFY-0 通知、审计和用量

责任：`MAIN_FILE_DELIVERY_OWNER`、`MAIN_MOBILE_FACADE_OWNER`

1. 缓存 READY、FAILED、QUOTA_WAITING 通过 `NotificationApplicationService.upsertSystemNotification` 通知任务发起人。
2. 通知 metadata 只保存 opaque preparationId/shareId，不保存签名 URL 或提取码。
3. 移动门面提供当前账号自己的文件交付任务/通知读取接口；不得复活旧的无状态“待下载占位页”。
4. 小程序消息徽标可以把文件交付未读数计入统一提醒，但文件任务不伪装成一对一聊天消息。
5. 审计至少覆盖准备、缓存完成/失败、创建、提取码失败、签发下载、续期、撤销、淘汰和管理员操作。
6. 日用量表由 COS 访问日志与应用事件幂等汇总，区分上传字节、签发会话、成功 GET/Range 字节和缓存命中。

## 六、移动门面与小程序任务

### MOBILE-FACADE-0 移动会话接口

责任：`MAIN_MOBILE_FACADE_OWNER`

建议扩展：

- `backend/delivery-mobile/src/main/java/com/zhuoyu/delivery/mobile/file/MobileUnifiedFileRoutes.java`
- 新增 `MobileFileDeliveryController.java`
- 新增 `MobileFileDeliveryService.java`
- 新增聚焦测试和移动契约测试。

移动门面只负责：

- 读取移动会话并用 `MobileUnifiedFileAccessGuard` 逐次复核项目与 DOWNLOAD 权限。
- 将 opaque fileId/revisionId 解析为共享文件交付命令。
- 返回共享 DTO，不复制 COS、缓存或分享业务逻辑。
- 项目切换、成员撤权、账号停用、文件回收后立即拒绝新的操作。

main 完成后必须提供一个只包含平台契约和移动门面的安全回流提交；小程序不得摘取整个 main。

### MINI-0 契约同步与 API Port

责任：`MINIAPP_OWNER`

先同步 main 白名单提交，再修改：

- `packages/platform-contracts/**` 的获准生成物。
- `miniapp/src/api/mobile-paths.ts`
- `miniapp/src/api/mobile-api.ts`
- 新增 `miniapp/src/api/file-delivery-port.ts`
- 对应契约、路径和运行时校验测试。

Port 必须校验 projectId、fileId、revisionId、preparationId、shareId、状态、字节进度和到期时间；任何作用域不一致都关闭失败。

### MINI-1 极速分享状态机

责任：`MINIAPP_OWNER`

建议新增：

- `miniapp/src/domain/file-delivery/share-flow.ts`
- `miniapp/src/domain/file-delivery/preparation-state.ts`
- `miniapp/src/stores/file-delivery.ts`

状态机覆盖：

- 命中缓存后立即进入分享设置。
- 未命中进入 QUEUED/UPLOADING/VERIFYING。
- 页面隐藏或切换项目后任务继续存在，但旧项目 UI 不接收迟到结果。
- 前台按退避轮询真实进度；后台依靠服务端通知，重新进入时恢复任务。
- FAILED、SOURCE_INVALID、QUOTA_WAITING 显示稳定中文提示和合法重试动作。
- 相同文件版本重复点击复用幂等任务，不产生重复上传。

### MINI-2 文件详情与分享面板

责任：`MINIAPP_OWNER`

修改：

- `miniapp/src/components/file-manager/FileManagerDetailSheet.vue`
- `miniapp/src/components/file-manager/FileSelectionBar.vue`
- `miniapp/src/pages/tabs/files.vue`
- 新增 `FileShareSettingsSheet.vue`、`FileDeliveryProgressSheet.vue`、`FileShareResultSheet.vue`。

交互规则：

- 所有 OBJECT_STORED 且具备 DOWNLOAD 的文件显示“极速分享链接”。
- 小于等于 10MiB 同时提供次要“发送原文件”。
- 大于 10MiB 取消原文件发送入口。
- 不可预览格式继续灰色显示“不可预览”，与分享能力无关。
- 设置页只提供 1/3/7/30 天和 1/5/10/30/100 次。
- 结果页支持小程序卡片、复制链接、复制提取码、复制组合文本、续期和撤销。
- 准备页显示真实字节、百分比和阶段，可收起；不得伪造循环百分比。

### MINI-3 小文件临时缓存与微信发送

责任：`MINIAPP_OWNER`

重构 `miniapp/src/services/unified-file-actions.ts`：

1. 以 projectId + fileId + revisionId + checksum 作为当前微信会话的临时文件缓存键。
2. 预览下载完成后允许同一固定版本复用到原文件发送。
3. 分享下载展示真实 `downloadTask.onProgressUpdate` 进度。
4. 票据过期只重新申请一次；业务拒绝不重试。
5. 用户取消 `shareFileMessage` 视为正常返回。
6. 小程序退出或版本变化后清理旧缓存索引，不将文件保存为永久本地资产。

### MINI-4 启动页居中修复

责任：`MINIAPP_OWNER`

修改 `miniapp/src/pages/auth/loading.vue`：

- 新增共同居中容器包住 Logo 与进度条。
- 轨道宽度保持约 320rpx，容器自身居中，不依赖父级 stretch。
- 填充继续只动画 `transform: scaleX()`。
- 保留 reduced-motion 和现有非阻塞登录关键路径。

先增加视觉契约测试，证明当前结构失败，再最小修复。

## 七、DataHub Web 与协同 Web 任务

### DATAHUB-0 高速下载和分享入口

责任：`MAIN_DATAHUB_UI_OWNER`

修改现有：

- `frontend/src/modules/data-steward/api/dataSteward.ts`
- `frontend/src/modules/data-steward/components/AssetProjectFileBrowser.vue`
- `frontend/src/modules/data-steward/pages/AssetProjectDetailPage.vue`
- 下载启动器和对应测试。

实施要求：

- 保留已有 `cloudCacheHit` 与“高速下载”展示，扩展为权威 cacheState、preparationId 和真实进度。
- 缓存命中时直接创建登录态高速下载会话。
- 未命中时显示“正在准备高速下载”，允许离开页面，完成后站内通知。
- 增加“创建分享”和“分享管理”，不在页面保存明文提取码。
- 旧受控下载作为故障应急，不作为大文件默认链路。
- 去除或隔离旧按 fileId 的云缓存探测，避免新旧结果混用。

### DATAHUB-1 缓存与分享管理

责任：`MAIN_DATAHUB_UI_OWNER`

为有权限用户提供我的分享列表、次数、到期、续期和撤销；为超级管理员提供 200GiB 用量、受保护、可淘汰、排队和近 30 日流量。管理员看不到提取码明文。

### COLLAB-0 后续消费门禁

本阶段只冻结协同接口，不强制与小程序首版同批发布。后续协同 Web 接入时：

- 复用 DataHub 统一文件身份和分享服务。
- 协同项目会话负责当前项目和动作校验。
- 不建立 `collab_*` 文件缓存或分享副本表。
- 撤权、回收和项目停用与 DataHub、小程序结果一致。

## 八、测试先行与命令

每个任务遵循红灯、最小实现、绿灯、重构。不得只以新增测试数量代表完成。

### 8.1 后端聚焦与全量

```bash
cd backend
./mvnw -pl delivery-shared,delivery-data-steward,delivery-mobile,delivery-app -am test
./mvnw test
./mvnw -pl delivery-app -am clean package -DskipTests
```

还需新增一个隔离脚本，例如：

`scripts/dev/check-file-delivery-cos-share-isolated.sh`

脚本必须使用 run-id、隔离 MySQL、测试 COS Bucket/前缀、隔离服务端口和安全清理；不得清理其他任务占用的 18184。

### 8.2 平台契约

```bash
cd packages/platform-contracts
pnpm test
pnpm typecheck
pnpm check:generated
```

如增加独立生成器，还必须有对应 `check:generated:file-delivery` 漂移门禁。

### 8.3 小程序

```bash
cd miniapp
pnpm test
pnpm typecheck
pnpm build:weixin
pnpm build:experience
```

开发版本上传、体验版选择和正式发布分别记录。

### 8.4 DataHub 前端

```bash
cd frontend
pnpm test
pnpm typecheck
pnpm build
```

## 九、隔离验收矩阵

### 9.1 功能

- 10MiB：原文件发送和极速分享都可用。
- 100MiB、1GiB：只走极速分享。
- 缓存命中 P95 在 2 秒内进入分享设置。
- 未命中显示真实字节进度，可离页、恢复和收到通知。
- 同一版本并发十次只产生一份 COS 对象和一个当前上传任务。
- 外部无账号输入正确提取码可下载；错误码、过期、次数耗尽、续期和撤销符合规格。
- Range 与重新签名续传不重复扣次数。
- DataHub 与小程序看到同一 cacheState 和 shareState。

### 9.2 安全

- A 项目账号不能准备、分享或下载 B 项目文件。
- 账号停用、项目撤权、精确下载权限撤销、项目停用、文件回收和版本变化立即拒绝新会话。
- NAS_ONLY 返回 `SOURCE_NOT_OBJECTIFIED`。
- Bucket 公共访问失败；只有短时签名 URL 可读固定对象。
- 响应、日志、审计和前端不泄露 Secret、提取码、对象键、MinIO/NAS 路径或完整签名 URL。
- 五次错误提取码冻结十分钟，速率限制有效。

### 9.3 缓存和费用

- 预约并发不能突破 200GiB。
- 180GiB 触发清理并向 160GiB 回落。
- 活跃分享、UPLOADING 和 VERIFYING 不被淘汰。
- 全部受保护时任务排队，不删除有效缓存。
- COS 成功 GET/Range 日志幂等回流热度和字节数；创建链接不增加热度。
- 删除缓存不改变 DataHub 文件台账和公司 MinIO 对象。

### 9.4 真机与浏览器

- iPhone、Android 分别验证小文件原文件发送、极速分享、后台通知和外部下载。
- 真实 10MiB、100MiB、1GiB 文件记录公司上行、COS 准备、接收端下载三个阶段。
- 桌面 Chrome 验证 DataHub 高速下载、创建分享和管理分享。
- 证明缓存命中后的文件字节不经过当前 5.5Mbps VPS。
- Logo 和进度条在不同 iPhone/Android 宽度保持同一中心线。

## 十、提交与 main 协作顺序

建议提交序列：

1. `docs(file-delivery): accept design and implementation plan`
2. `feat(contracts): freeze file delivery and secure share contracts`
3. `feat(file-delivery): add cache and share ledger`
4. `feat(file-delivery): add private COS gateway and cache worker`
5. `feat(file-delivery): enforce quota eviction and access log heat`
6. `feat(file-delivery): add secure share and public download sessions`
7. `feat(mobile): expose file delivery facade`
8. `feat(datahub): consume high-speed download and share module`
9. `feat(miniapp): add high-speed share flow`
10. `fix(miniapp): align loading brand and progress`
11. `test(file-delivery): close isolated COS and security gates`

协同规则：

- main 先完成 2 至 7，并向小程序返回共享契约/移动门面允许同步的窄提交 SHA。
- 小程序只同步白名单，不摘取 Flyway、Worker、DataHub UI 或整个 main 历史。
- 小程序完成 9 至 10 后生成独立候选 SHA，交 main 评审，不自行操作正式后端。
- main 在统一 JAR 与测试 Bucket 完成 11 后，再申请正式发布授权。

## 十一、正式发布顺序与回滚

### 11.1 基础设施预备

1. 创建企业私有测试 Bucket 和正式 Bucket，配置服务端加密、CORS、访问日志和分片生命周期。
2. `download.zhuoyusmart.top` 保持提取页入口；实际文件使用 COS 短时地址。
3. 私密配置写入权限为 600 的服务端文件或等价密钥服务。
4. 发布前验证当前 8080、Flyway、MinIO 和 Worker 指纹并生成回滚包。

### 11.2 后端灰度

1. fresh MySQL 和正式结构快照执行新迁移。
2. 统一候选只在隔离端口与测试 Bucket 验收。
3. 用户明确授权后备份正式数据库并切换统一 JAR。
4. Flyway、健康、DataHub、协同、移动登录、对象化 Worker 和普通下载回归全部通过。
5. COS 配置关闭时旧普通下载仍可用；新分享明确 unavailable，不影响平台启动。

### 11.3 前端和小程序

1. 发布公开提取页与 DataHub 静态包，保留可独立回滚备份。
2. 上传微信开发版本，完成双真机验收。
3. 用户手动选为体验版，继续真实分享测试。
4. 微信正式版本另行提交审核和发布；不得把开发上传称为正式上线。

### 11.4 回滚

- 后端回滚旧 JAR 与启动配置；新表保留但新功能关闭，不回写或删除源文件。
- 前端独立回滚旧静态包。
- 小程序回退体验版/正式版按微信平台流程处理。
- COS 新缓存可保留待排查或由安全清理任务删除；回滚不得删除 DataHub MinIO 源文件。
- 任一 P0/P1：跨项目、公开 Bucket、权限撤销无效、checksum 不一致、超出 200GiB 或签名泄露，立即停止发布并回滚。

## 十二、完成定义

只有同时满足以下条件，才能称为本批完成：

- DataHub 是唯一文件台账，MinIO 是唯一可信源内容，COS 仅为可删除缓存。
- 三端调用同一缓存和分享服务，没有复制 SQL 或第二套分享表。
- 小程序大文件不再走“手机下载后再上传微信”的默认链路。
- 200GiB 配额、180/160GiB 清理、热度与引用保护经并发验证。
- 无账号提取码分享的有效期、次数、撤销、风控和失效条件全部通过。
- 真实 COS 下载不经过 5.5Mbps VPS，并完成 10MiB、100MiB、1GiB 实测。
- DataHub 高速下载可复用同一缓存；小程序与 DataHub 状态一致。
- 正式后端、数据库、DataHub 静态包和微信版本均有独立发布记录与回滚材料。
