# 统一文件当前版本缩略图实施计划

## 范围

本批是版本化缩略图设计的第一阶段，仅交付：

1. `UnifiedFileDetail.thumbnail` 可空摘要；
2. 当前 revision 的严格缩略图投影；
3. Collab 与移动端短时受控缩略图票据；
4. OpenAPI 与 `@zhuoyu/platform-contracts` 生成契约。

本批不修改 `collaboration-frontend/**`，不向 `UnifiedFileBrowserEntry` 增加字段，
不实现首次预览生成 Worker，也不操作正式 8080、数据库或 MinIO。

## 提交顺序

1. **CONTRACT**：先以失败测试冻结 `UnifiedFileThumbnail`、`FileDetail.thumbnail`、
   `ThumbnailAccessTicket`、稳定错误码、OpenAPI 与生成 TypeScript。
2. **DB/PROJECTION**：追加下一空闲迁移，建立版本化缩略图投影和短时票据台账；
   只回填可严格证明的当前普通预览缩略图与 BIM-LW V2 `THUMBNAIL_IMAGE`。
3. **QUERY**：详情查询只读取同 project/file/current revision/source object version 的
   当前 READY 投影；旧版本、歧义、对象不可读均返回 `thumbnail=null`。
4. **ACCESS**：Collab workspace 与移动会话分别逐次复核账号、项目、成员和 PREVIEW，
   共用同一缩略图解析与对象读取服务；票据只返回 opaque content path。
5. **VERIFY**：聚焦测试、全后端、MySQL 8.4 fresh/V98 upgrade、OpenAPI 生成一致性、
   18184 隔离 HTTP 与对象 Range；保持 `NOT_RELEASED`。

## 回流边界

协同端 consumer 只需按顺序同步 CONTRACT 提交及后续生成契约提交；不得覆盖其正在
开发的 `collaboration-frontend/**`。后端整合提交由 main 保留，不要求前端分支摘取。
