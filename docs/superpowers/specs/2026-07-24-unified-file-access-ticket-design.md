# 统一文件预览与下载票据设计

日期：2026-07-24

状态：`主线冻结；仅授权候选实现与隔离验证，不授权正式发布`

## 一、目标

DataHub、Collab 和微信小程序共享同一套文件访问身份、动作和响应 DTO，但各端继续
使用自己的登录态转换器。任何客户端都不能直接获得 NAS 路径、MinIO bucket、
object key、`storage_uri`、数据库主键或长期签名地址。

本设计只解决已对象化文件的预览和下载。它不新增第二套文件台账，不打开 NAS
fallback，不实现上传、版本切换、回收或物理清理。

## 二、共享响应契约

新增 `UnifiedFileAccessTicket`：

- `projectId`：公开项目身份字符串。
- `fileId`：统一 opaque 文件身份，例如 `lfh_` 或 `cfh_`。
- `revisionId`：票据绑定的 opaque revision；存量无业务 revision 时为 `null`。
- `action`：只允许 `PREVIEW` 或 `DOWNLOAD`。
- `contentPath`：同源、短时、opaque 的受控内容路径。
- `expiresAt`：ISO-8601 过期时间。
- `rangeSupported`：固定为 `true`。

客户端只能使用 `contentPath` 访问内容，不能自行拼接底层存储地址。

## 三、Collab 路由

当前版本：

- `POST /api/collaboration/projects/{projectId}/files-v2/files/{fileId}/preview-tickets`
- `POST /api/collaboration/projects/{projectId}/files-v2/files/{fileId}/download-tickets`
- `POST /api/collaboration/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/preview-tickets`
- `POST /api/collaboration/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/download-tickets`
- `GET /api/collaboration/asset-content/{opaqueHandle}`

创建票据必须携带当前 Collab workspace 会话。内容读取继续使用 opaque
`contentPath`，每次完整读取或 Range 读取均重新复核 workspace、实时成员、动作权限、
资源项目归属、生命周期和固定对象版本。

DataHub 和小程序后续各自提供认证适配路由，但必须返回同一个
`UnifiedFileAccessTicket`，不得直接复用 Collab workspace token。

## 四、安全门禁

签发和每次内容读取都必须 fail-closed：

1. workspace 已锁定请求项目。
2. 当前账号仍启用、仍是项目成员，`memberAuthVersion` 未变化。
3. 动作权限分别为 `FILE:PREVIEW:PROJECT` 或 `FILE:DOWNLOAD:PROJECT`。
4. opaque file/revision 能唯一解析且属于同一项目。
5. 文件和祖先生命周期允许访问；直接回收、隔离、删除或状态矛盾均拒绝。
6. 存储状态必须为 `OBJECT_STORED`，active object version 与对象本体真实可读。
7. revision、object version 和 checksum 必须与签发时冻结目标一致。
8. `NAS_ONLY` 返回 `FILE_NOT_OBJECTIFIED`。
9. 对象台账存在但本体不可读返回 `FILE_OBJECT_REPAIR_REQUIRED`。
10. 跨项目、撤权、回收、版本错配、过期或变更后的旧票据全部拒绝。

`PREVIEW` 票据不能获得下载语义；不安全的媒体类型即使使用预览票据也以附件方式
返回，并强制 `nosniff`、`no-store` 和严格 CSP。

## 五、Range 与重放语义

浏览器预览 PDF、音视频和大文件必须多次发起 Range，因此内容句柄是五分钟内、
绑定同一用户/项目/文件/版本/动作的短时访问会话，而不是只能读取一个字节段的一次性
令牌。

允许的重复请求仅限：

- 票据未过期；
- workspace、成员、权限和资源状态未变化；
- 始终读取同一冻结对象版本；
- 始终保持原动作语义。

撤权、回收、对象修复状态、版本绑定不一致、过期或跨动作使用均视为无效重放并
fail-closed。这样既避免旧票据越权，也不会破坏标准浏览器 Range 播放和 PDF 预览。

## 六、M3Y 依赖

当前已有 `StorageService.openExactObjectVersion`、业务 revision 固定绑定和
Collab 访问会话，可安全实现已对象化文件访问，不依赖 M3Y-5B multipart 或 M3Y-5C
写命令。

仍受以下边界约束：

- M3Y-5A2 完成前，动态 NAS 身份变化仍由对象化治理负责，票据只信 active object
  version，不信 NAS 路径。
- M3Y-5C/FM-4 完成前，只能保证文件自身回收立即失效；统一祖先回收 epoch 仍是写
  命令阶段门禁。
- M3Y-6 前不得通过票据流程解除引用或删除对象字节。

因此本批可以解除 FM-1 的真实预览/下载接线阻塞，但不能宣布完整文件管理器完成。

## 七、候选验收

只允许使用 `18184 + 隔离 schema + 受限账号 + 一次性 MinIO`：

- OBJECT_STORED 预览、下载和 Range `206`。
- 跨项目拒绝。
- NAS_ONLY 与 OBJECT_REPAIR_REQUIRED 拒绝。
- 文件回收或成员撤权后旧票据失效。
- opaque file 与 revision 错配拒绝。
- 过期句柄拒绝。
- 响应和日志敏感字段扫描。
- 候选进程、数据库账号/schema、MinIO 对象和临时文件完整清理。

正式 `8080`、正式数据库、正式 MinIO、Autopilot/Worker 和公网静态站点必须保持
不变。
