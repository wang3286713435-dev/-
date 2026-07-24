# MOBILE-ACCESS 主线交接

## 结论

MOBILE-ACCESS 已在主线实现并通过隔离候选验证，但未发布到正式 `8080`、正式数据库、正式 MinIO 或公网。

- 主线前置：`a351bf047f2eb269d749978c64c0a9a2113ef909`
- 主线实现：`42ce5375`
- 小程序消费契约回流：`e8ad39b3`
- 新增 Flyway：无。复用已保留的 V59 票据字段。

## 已冻结接口

```text
POST /api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/preview-tickets
POST /api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/download-tickets
POST /api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/preview-tickets
POST /api/mobile/v1/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/download-tickets
GET  /api/mobile/v1/file-content/{ticket}
```

唯一允许的票据内容前缀为：

```text
/api/mobile/v1/file-content/
```

所有 `projectId/fileId/revisionId/ticket` 均由客户端按单个 URL segment 编码。`fileId` 和 `revisionId` 保持 opaque，不得转成数据库主键。

## 安全语义

- 只接受移动登录会话，不接收或复用 Web workspace token。
- 签发和每次内容读取都复核账号、当前项目、项目成员、`authVersion`、动作权限和资源归属。
- 当前版本签票会冻结为明确的 `revisionId` 和对象版本。
- 指定历史版本只接受明确的 `revisionId`；当前详情不能冒充历史版本列表。
- 票据有效期为 5 分钟，并绑定移动会话、用户、项目、文件、版本和 PREVIEW/DOWNLOAD 动作。
- 跨会话、跨项目、撤权、回收、过期、对象版本变化或对象不可读均 fail-closed。
- `NAS_ONLY` 返回未对象化，不静默读取 NAS；`OBJECT_REPAIR_REQUIRED` 返回修复阻断。
- API 不返回 NAS 路径、bucket、object key、storage URI、数据库主键或存储签名 URL。

## 大文件与 Web 回退

- 内容接口支持单段 `Range`，小程序可使用原生下载能力分段读取，不要求把整个文件载入前端内存。
- 本批不签发 MinIO/S3 直连地址，也不把移动票据转换成 Web workspace token。
- 超大文件仍使用 DOWNLOAD 票据和同源内容接口；如小程序运行时自身达到文件大小限制，只能提示用户稍后使用网页版。
- “从小程序安全跳转网页版并继续下载”需后续单独冻结一次性 mobile-to-web launch 契约，未完成前不得用长期 URL 或底层对象地址绕过。

## 验证证据

- `delivery-mobile`：`58/0`
- OpenAPI 契约：`2/0`
- 主线共享 TypeScript 契约：`7/0`，typecheck 通过
- 小程序消费契约：`33/0`，小程序 typecheck 通过
- `18184 + 隔离 schema + 受限账号 + 一次性 MinIO`：`PASS=44 FAIL=0`
- 覆盖当前版本、指定版本、预览、下载、Range、跨项目、跨会话、NAS_ONLY、过期、撤权、回收及敏感字段扫描
- 正式 `8080` PID/JAR/SHA 与 Flyway 前后不变；所有隔离资源已清理

## 小程序同步顺序

当前 `codex/miniapp-v1-integration@ae1f6a31` 只需继续：

```text
e8ad39b3  feat(contracts): backport mobile file access tickets
```

从较早的 `c007c64c` 重建时，完整窄提交顺序为：

```text
2df33672
ada9be32
fcaf6bac
9488c58a
e0c92977
0a08a150
22857f7a
ae1f6a31
e8ad39b3
```

小程序下一步只消费 `UnifiedFileAccessTicket` 和共享路径 builder，实现当前版本预览/下载。历史版本 UI 继续等待版本列表 DTO/route，不得自行推断。

## 发布边界

这是开发与隔离验收基线，不授权：

- 切换正式 `8080`
- 推进正式数据库或正式 MinIO
- 发布公网或启用小程序生产入口
- 将 MOBILE-ACCESS 表述为小程序已上线
