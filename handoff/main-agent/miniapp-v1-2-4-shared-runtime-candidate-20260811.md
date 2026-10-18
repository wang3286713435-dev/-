# 小程序 V1.2.4 共享运行时候选交接

日期：2026-08-11

裁决：`GO_FOR_MAIN_INTEGRATION / NO_GO_FOR_FORMAL_RELEASE / NOT_RELEASED`

## 固定基线与提交

- main 父基线：`f1631d404b92ea68fd2f83826283485efaab6136`
- 小程序冻结父基线：`f77e1f4028a8f5b9790ac0d9ea28e53b300d37b6`
- 小程序唯一允许同步的消费契约：`a56ae3cc`，仅修改 `packages/platform-contracts/**`
- 共享运行时提交顺序：
  1. `624c6d47` 文件交付与安全分享基础契约
  2. `5263da02` V91 缓存与分享台账
  3. `a8876191` 私有 COS SDK Gateway
  4. `65f189ef` 可续传缓存 Worker
  5. `c7162ade` 移动准备门面
  6. `44459e38` V1.2.4 共享 DTO 与路由
  7. `8ba794cf` 精确文件可用原因
  8. `655f1ea9` 安全分享 Java/OpenAPI/TypeScript 契约
  9. `74dcbacc` 配额、分享、公开下载和通知运行时
  10. `8cfd81dc` nullable OpenAPI 引用生成修正
  11. `98d587a1` 私有 COS 最小权限配置与关闭式检查

## 迁移与制品

- 迁移：`V91__file_delivery_cache_and_share_ledger.sql`
- V91 SHA-256：`f75dd9ef6c8987b0a15e9d543ebdeee319d8b31a6516a490ec499bfa1072a73a`
- V91 建立 9 张统一台账：源版本、缓存对象、准备任务、分享授权、分享码风险、访问会话、下载会话、通知关联和访问热度。
- 统一候选 JAR SHA-256：`b45c484c6557a438ff68c5eb6d915e11bd74c4a9b8f42b5f39a3e2fe2a6e9869`
- MySQL 8.4：fresh V1→V91、V90→V91、并发下载计次，共 `3/3`，无跳过。
- 全后端 clean package：`2610` 执行，`2504` 通过，`106` 条环境条件跳过，失败/错误 `0/0`。
- 主线 contracts：`58/58`、typecheck、generated check 全绿。
- 小程序消费回流：contracts `39/39`、小程序 `450/450`、发布契约 `20/20`、typecheck、微信生产构建全绿；仍为 `LOCAL_CANDIDATE`。

## 功能证据

- 配额：200 GiB 硬上限、180 GiB 触发、清理至 160 GiB；按物理对象去重，保护准备中、活动分享和下载中对象，只淘汰 COS 缓存。
- 分享：固定 project/file/revision/objectVersion/checksum；提取码只存强摘要；五次失败锁定；过期、撤销、次数耗尽、源变化、回收及撤权关闭失败。
- 公开下载：短时 COS URL、HEAD 大小/checksum 复核、Range、同一会话成功计次幂等、`no-store` 与敏感字段扫描。
- 通知：READY/FAILED 复用现有站内通知，同一准备任务稳定幂等，通知失败不破坏缓存状态。
- 18184：health UP；OpenAPI 包含 DataHub、移动与 public 路由；功能/COS 关闭时公开接口稳定返回 `COS_TEMPORARILY_UNAVAILABLE`，无裸 500/502。

## availabilityReason

- 稳定值：`AVAILABLE`、`SOURCE_MISSING_CONFIRMED`、`NOT_OBJECTIFIED`、`PROCESSING`、`RECYCLED`、`ACCESS_REVOKED`、`UNSUPPORTED_PREVIEW`。
- 服务端判定顺序：可读 active object 优先；否则确认源缺失；再判断处理中与未对象化。客户端不读取 NAS/MinIO 定位自行猜测。
- 正式库只读抽样：项目 505 的两份截图 PDF 对应内部文件 `18643/18644`，均为源缺失、处理状态已结束且 active object 数为 0，因此稳定映射为 `SOURCE_MISSING_CONFIRMED`；未按文件名或 ID 硬编码。
- 正式库只读统计：文件总数 `114293`，其中确认源缺失 `8649`，确认源缺失 PDF `4778`。目录与详情 adapter 专项 `19/19`，策略专项 `1/1`。

## COS 与正式发布阻断

- COS 必须由 SDK 访问，不使用 cosfs；支持 multipart、HEAD、Range、删除、短时签名 URL、AES256 服务端加密和分片中止。
- Gateway 单元专项 `5/5`；真实 COS 集成测试因本机 0600 测试桶配置缺失而条件跳过 `1`。未读取或写入正式 COS。
- 配置助手：`scripts/dev/configure-file-delivery-cos.sh`；关闭式检查：`scripts/dev/check-file-delivery-cos-config.sh`；最小 CAM：`scripts/dev/render-file-delivery-cos-cam-policy.sh`。
- 正式发布前必须在获批专用测试桶完成 region/bucket、multipart、HEAD、Range、删除和故障关闭式验证。
- 当前公开下载成功次数依赖客户端成功回执；正式对外前还需补 COS 访问日志或等价可信服务端对账，防止恶意客户端省略回执。这不阻塞主线集成，但阻断正式公开分享发布。

## 环境边界与清理

- `18184` 已停止并确认无监听；一次性 MySQL 容器已停止并删除；未留下测试凭据。
- 正式 `8080`：PID `8459`、health `UP`、原 JAR SHA-256 `1845cb1f02b3d9c9e0624fbf32aea99ebb79eb4755211a458fe93d18377296a2`。
- 正式 Flyway：`90:0`；未切 JAR、未迁移正式库、未写正式 MinIO/COS、未修改对象化队列、未上传小程序。
