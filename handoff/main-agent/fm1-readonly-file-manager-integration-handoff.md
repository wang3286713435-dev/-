# FM-1 只读文件管理器集成交接

## 结论

FM-1 已接入 MAIN-QUERY-1 的四个真实只读接口，并以两笔窄提交合入
`main@843b6082`，但仍是默认关闭的候选能力，不代表正式发布：

- 根目录读取
- 目录按层读取
- 服务端游标分页与项目搜索
- 文件详情

候选通过 `VITE_COLLAB_UNIFIED_FILE_MANAGER=true` 开启。默认构建继续使用原文件页，
避免在 opaque 文件访问票据尚未完成前影响正式协同端。

主线提交：

- MAIN-QUERY-1：`25998436`
- FM-1 UI：`4205e3a6`
- FM-1 真实只读接线：`843b6082`

## 已冻结边界

- 项目和 workspace 会话由后端复核。
- 目录、文件和版本继续使用 `ldh_`、`lfh_`、`lrh_` opaque 身份。
- 前端页码仅映射服务端 cursor，不拉取全量文件做客户端分页。
- `LEGACY_HYBRID` 根目录只在前端映射为空根节点，不暴露底层主键。
- 目录统计尚无服务端字段，界面显示“按需打开”，不伪造 0 个文件或 0 B。
- 文件详情读取真实 detail DTO。
- 本批不开放新文件页的预览和下载按钮。待 FM 共享访问票据支持 opaque `fileId/revisionId` 后再接入。

## 验证

- collaboration frontend tests: 261/261
- typecheck: PASS
- default production build: PASS
- candidate production build: PASS
- MAIN-QUERY-1 isolated: PASS=23 FAIL=0
- candidate resources: cleaned
- formal 8080/Flyway: unchanged

## 后续门禁

FM-1 已合入 `main`，不能发布。正式切换仍依赖：

1. opaque 文件预览/下载票据
2. FM-2 写命令 Facade
3. M3Y-5B multipart
4. M3Y-5C 逻辑目录
5. M3Y-6 回收与对象 GC
