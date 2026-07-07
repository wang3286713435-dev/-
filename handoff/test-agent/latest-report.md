# 测试 Agent 最新报告：REMOTE-DEMO-2 外出员工大文件下载加速基础能力验收

## 1. 测试结论

结论：通过。

本轮按用户要求做轻量验收，不做全量浏览器逐页测试。重点覆盖：

- 后端构建、前端构建、健康检查。
- REMOTE-DEMO-2 加速下载专项脚本。
- 503 / 506 file-access 回归。
- 小文件普通受控 file-access、大文件 `ACCELERATED_DOWNLOAD_CANDIDATE`。
- 加速票据 5 分钟有效，绑定 `userId / projectId / fileId / action / traceId / downloadMode`。
- Range 请求返回 `206`、`Accept-Ranges`、`Content-Range`。
- 无下载权限用户无法创建加速票据。
- 响应与前端可见文本不泄露 NAS 路径、bucket、object key、`storage_uri`、token、secret。
- 文件管理器大文件右键显示“加速下载”，小文件仍显示普通“下载”。
- 本批新增迁移和脚本已纳入 Git，不存在运行期 `??` 文件。

当前未发现 P0 / P1 / P2。建议主 agent 进入 REMOTE-DEMO-2 收口判断。

## 2. 执行命令与结果

已执行：

```bash
cd /Users/vc/Documents/数字化交付平台/backend
./mvnw -pl delivery-app -am -DskipTests package

cd /Users/vc/Documents/数字化交付平台
corepack pnpm --dir frontend build
curl -fsS http://127.0.0.1:8080/actuator/health
bash scripts/dev/check-remote-demo2-accelerated-download.sh http://127.0.0.1:8080 admin 123456 503
bash scripts/dev/check-phase2-batch4-file-access.sh http://127.0.0.1:8080 admin 123456 503 506
git diff --check
git diff --cached --check
```

结果：

- 后端构建：PASS。
- 前端构建：PASS，仅保留既有 Vite chunk size warning。
- 后端健康检查：PASS，返回 `{"status":"UP"}`。
- `check-remote-demo2-accelerated-download.sh`：PASS=15 FAIL=0。
- `check-phase2-batch4-file-access.sh`：PASS=18 FAIL=0。
- `git diff --check`：PASS。
- `git diff --cached --check`：PASS。

## 3. REMOTE-DEMO-2 专项结果

专项脚本实测通过：

- 小文件策略为 `STANDARD_FILE_ACCESS`。
- 大文件策略为 `ACCELERATED_DOWNLOAD_CANDIDATE`。
- 小文件普通下载可用。
- 大文件加速下载票据可创建。
- 加速票据响应未泄露 raw path / bucket / object key / secret。
- Range 分段读取通过，脚本验证 `Range: bytes=0-15` 返回 `206`，并包含 `Accept-Ranges: bytes` 与 `Content-Range: bytes 0-15/...`。
- 无下载权限查看者创建加速票据被拒绝，错误码为 `ASSET_FILE_DOWNLOAD_FORBIDDEN`。
- 下载策略、普通下载、加速下载相关动作有审计记录。

## 4. 票据绑定与有效期补查

代码与迁移补查通过：

- `V42__remote_demo2_accelerated_download_tickets.sql` 给 `data_file_access_tickets` 新增 `trace_id` 和 `download_mode`。
- `FileAccessTicketRepository.insert(...)` 写入 `ticket / file_id / project_id / user_id / action / trace_id / download_mode / status / expires_at`。
- `AssetApplicationService.createFileAccessTicket(...)` 中 `expiresAt = Instant.now().plus(5, ChronoUnit.MINUTES)`。
- 加速下载票据使用 `action=DOWNLOAD`、`downloadMode=ACCELERATED`，并返回 `traceId`。
- 打开票据时会重新按票据中的 `userId / fileId` 校验文件权限和生命周期。

## 5. 503 / 506 file-access 回归

`check-phase2-batch4-file-access.sh http://127.0.0.1:8080 admin 123456 503 506` 通过：

- 管理员预览、下载通过。
- 查看者可预览但不能下载。
- 交付工程师可预览和下载。
- 无项目权限用户不能创建跨项目访问票据。
- catalog 详情和列表不暴露真实 NAS 路径。
- 路径失效文件不能创建访问票据且错误清晰。
- OpenAPI 包含文件访问票据接口。
- 预览、下载、拒绝、失败动作均有审计。

## 6. 前端轻量验收

已做一次轻量浏览器验收，不做全量逐页测试：

- 登录 `admin / 123456`。
- 打开 `http://127.0.0.1:5173/data-steward/assets/503?tab=files`。
- 创建两条临时文件资源用于 UI 检查：
  - 大文件：60 MB。
  - 小文件：30 B。
- 搜索 `REMOTE-DEMO-2-UI` 后页面只显示两条临时测试文件。
- 大文件右键菜单显示“加速下载”，并提示“仍会校验权限并记录审计”。
- 小文件右键菜单显示普通“下载”，未误导成“加速下载”。
- 页面可见文本未出现真实 NAS 路径、bucket、object key、`storage_uri`、token、secret。
- 测试结束后已删除两条临时文件资源并清理 `/tmp` 样本文件。

## 7. 禁出字段与安全边界

专项脚本对接口响应做了禁出字段扫描，未发现：

- `/Volumes`
- `smb://`
- `nas://`
- `storage_path`
- `storage_uri`
- `storagePath`
- `storageUri`
- `object_key`
- `objectKey`
- `bucket`
- `SQL`
- `password`
- `secret`

前端轻量页面检查未发现真实底层路径或密钥值泄露。

说明：构建产物中存在正常代码标识，例如登录模块内部变量 `token`、脱敏规则中的 `storage_uri` 字符串和安全提示文案；这些不是敏感值泄露。本轮按“接口响应和用户可见内容是否暴露真实路径或密钥值”判定。

## 8. Git 范围检查

本批关键新增文件已纳入 Git：

- `A  backend/delivery-app/src/main/resources/db/migration/V42__remote_demo2_accelerated_download_tickets.sql`
- `A  scripts/dev/check-remote-demo2-accelerated-download.sh`

本批运行期文件为已跟踪修改：

- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/application/AssetApplicationService.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/controller/AssetController.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/dto/AssetDtos.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/repository/FileAccessTicketRepository.java`
- `frontend/src/modules/data-steward/api/dataSteward.ts`
- `frontend/src/modules/data-steward/components/AssetProjectFileBrowser.vue`

`git status --short | awk '$1 == "??" {print}'` 无输出，未发现运行期 `??` 文件。

## 9. P0 / P1 / P2

- P0：无。
- P1：无。
- P2：无。

## 10. 收口建议

建议主 agent 收口 REMOTE-DEMO-2。

本批当前能力定位清楚：这是“下载策略判断 + 加速下载票据 + 平台受控 Range 下载代理”的基础能力，不是生产级云侧下载加速 CDN / 专用大文件代理最终形态。后续若继续优化外网下载速度，应在不绕过权限、审计、票据和脱敏边界的前提下单开批次。
