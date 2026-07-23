# FM-1 opaque 文件访问候选集成报告

日期：2026-07-24

## 结论

- MAIN-QUERY-1 的只读目录、分页、搜索和详情能力已补齐统一短时预览/下载票据。
- Collab FM-1 已接入真实预览与下载入口，但功能开关继续默认关闭。
- 当前结果是已验证的主线候选，不代表正式发布；未切换 8080、正式数据库、正式 MinIO 或公网静态站点。

## 契约

- 当前版本预览：
  - `POST /api/collaboration/projects/{projectId}/files-v2/files/{fileId}/preview-tickets`
- 当前版本下载：
  - `POST /api/collaboration/projects/{projectId}/files-v2/files/{fileId}/download-tickets`
- 指定版本预览：
  - `POST /api/collaboration/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/preview-tickets`
- 指定版本下载：
  - `POST /api/collaboration/projects/{projectId}/files-v2/files/{fileId}/revisions/{revisionId}/download-tickets`
- 内容读取：
  - `GET /api/collaboration/asset-content/{opaqueHandle}`

响应仅返回同源 `contentPath`、opaque `fileId/revisionId`、动作和过期时间，不返回 NAS 路径、bucket、object key、storage URI、数据库主键或长期签名地址。

## 安全不变量

- 每次签票重新复核工作区、实时成员、项目权限、文件项目归属、生命周期和存储状态。
- 当前 revision 在查询与签票期间变化时返回 `FILE_ACCESS_TARGET_CHANGED`。
- 签票前实际探测绑定对象可读性；`NAS_ONLY` 与 `OBJECT_REPAIR_REQUIRED` 均拒绝，不静默回退 NAS。
- 内容读取再次复核工作区、成员授权版本、项目归属、绑定 revision/object version 和对象可读性。
- 跨项目请求会拒绝并撤销错误项目上下文令牌。
- 文件直接回收、成员撤权或授权版本变化后，旧票据立即失效。
- 票据有效期不超过 5 分钟，响应禁止缓存并支持受控 Range 读取。

## 验证

- 后端 9 模块完整测试：PASS。
- Collaboration 前端：`263 / 263` PASS。
- Collaboration 前端生产构建：PASS。
- platform-contracts：`5 / 5` PASS。
- 18184 + 隔离 schema + 受限账号 + 一次性 MinIO：`PASS=46 FAIL=0`。
- 覆盖真实对象预览、下载、Range 206、跨项目拒绝、NAS_ONLY 拒绝、修复态拒绝、直接回收失效、撤权失效和敏感字段扫描。
- 候选端口、隔离 schema、受限账号、一次性 MinIO 与临时文件已清理。
- 正式 8080 PID/JAR/SHA 与正式 Flyway 指纹前后不变。

## 未完成边界

- 父目录回收导致所有后代资源和旧票据即时失效，仍属于 FM-4 祖先回收契约。
- 本批未实现上传、版本切换、复制、移动、ZIP、回收站或 30 天对象清理。
- 本批未启用 `VITE_COLLAB_UNIFIED_FILE_MANAGER`，也未发布公网。
