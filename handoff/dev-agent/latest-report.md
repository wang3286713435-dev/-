# 开发 Agent 最新报告：REMOTE-DEMO-2 外出员工大文件下载加速专项

## 1. 本轮目标

优化外网访问 `datahub.zhuoyusmart.top` 时大文件下载慢的问题，先建立“下载策略判断 + 加速下载票据 + 受控 Range 下载代理”的基础能力。

本轮保持平台权限校验、审计和路径脱敏，不开放免登录下载，不暴露 NAS / MinIO 底层地址。

## 2. 改动文件列表

- `backend/delivery-app/src/main/resources/db/migration/V42__remote_demo2_accelerated_download_tickets.sql`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/application/AssetApplicationService.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/controller/AssetController.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/dto/AssetDtos.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/repository/FileAccessTicketRepository.java`
- `frontend/src/modules/data-steward/api/dataSteward.ts`
- `frontend/src/modules/data-steward/components/AssetProjectFileBrowser.vue`
- `scripts/dev/check-remote-demo2-accelerated-download.sh`
- `handoff/dev-agent/latest-report.md`

未修改 `docs/**`。

## 3. 后端实现

- 新增下载策略接口：
  - `GET /api/data-steward/assets/files/{fileId}/download-strategy`
  - 返回 `fileSizeBytes`、`largeFileThresholdBytes`、`storageStatus`、`readSource`、`objectReadable`、`downloadable`、`recommendedDownloadMethod`、`downloadProxyMode`、`traceId`。
- 新增加速下载票据接口：
  - `POST /api/data-steward/assets/files/{fileId}/accelerated-download-tickets`
  - 只允许大文件候选创建。
  - 继续校验项目权限和 `DATA_STEWARD_FILE_DOWNLOAD`。
  - 写入审计。
  - 票据 5 分钟有效。
  - 票据绑定 `userId / projectId / fileId / action / expiresAt / traceId / downloadMode`。
- 扩展现有受控 file-access 下载代理：
  - 支持 `Range: bytes=...` 单段请求。
  - 返回 `206 Partial Content`、`Accept-Ranges: bytes`、`Content-Range`。
  - 不返回真实 NAS 路径、bucket、object key、storage_uri。

## 4. 前端实现

- 文件管理器下载动作改为先查询下载策略。
- 小文件继续创建普通下载票据。
- 大文件创建加速下载票据，右键菜单显示“加速下载”。
- 批量下载入口清单支持普通下载和加速下载混合展示。
- 下载失败文案改为业务化提示：平台未执行写操作，也未暴露底层存储地址。

## 5. 安全边界

- 未暴露真实 NAS 路径。
- 未暴露 bucket / object key / storage_uri。
- 未公开 MinIO 端口。
- 未绕过平台 file-access 权限。
- 未做客户免登录下载。
- 未移动、删除、重命名、覆盖真实 NAS 文件。
- 未影响 Glandar Viewer、对象化后台队列、文件管理器现有预览/下载主链路。

## 6. 自测结果

```text
后端构建 PASS
前端构建 PASS
后端健康检查 PASS {"status":"UP"}
REMOTE-DEMO-2 专项脚本 PASS=15 FAIL=0
Phase2 Batch4 file-access 回归（503/506） PASS=18 FAIL=0
git diff --check PASS
```

专项脚本验证内容：

- 小文件策略为 `STANDARD_FILE_ACCESS`。
- 大文件策略为 `ACCELERATED_DOWNLOAD_CANDIDATE`。
- 下载策略和票据响应未发现 raw path / bucket / object key / secret。
- 小文件普通下载可用。
- 大文件加速票据可创建。
- 受控下载代理支持 Range 分段读取。
- 无下载权限查看者无法获取加速票据。
- 下载策略、普通下载、加速下载动作有审计记录。

## 7. 当前服务状态

- 后端保持运行：`http://127.0.0.1:8080`
- 前端保持运行：`http://127.0.0.1:5173`

## 8. 风险和未完成事项

- 本轮完成的是受控加速下载基础，不是生产级云侧大文件专用代理部署。
- 当前加速票据仍指向平台受控下载代理；后续如要进一步提速，可在云服务器增加专门的大文件代理或对象缓存层，但必须继续复用本轮的权限票据、审计和脱敏边界。
- 目前 Range 支持单段请求，已满足浏览器断点续传基础；多段 Range 暂未实现。
