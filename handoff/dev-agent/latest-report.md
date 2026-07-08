# 开发 Agent 最新报告：REMOTE-DEMO-3 云端缓存优先下载

## 1. 本轮目标

让员工下载文件时只看到两类动作：

- `下载`：云端没有缓存副本时，仍通过平台受控链路从公司本地实时拉取。
- `高速下载`：云端已有缓存副本时，直接从 `download.zhuoyusmart.top` 的云端缓存下载。

本轮保留登录、项目权限、下载权限和审计，不暴露真实 NAS 路径、MinIO bucket、object key、签名密钥或底层存储地址。云端缓存上限按 20GB 设计。

## 2. 完成内容

- 后端下载策略增加 `cloudCacheHit`：
  - 命中云端缓存：`CLOUD_CACHE_DOWNLOAD / CLOUD_EDGE_CACHE`。
  - 未命中云端缓存：继续走原受控下载或实时拉取。
- 加速票据支持两种结果：
  - 命中缓存时返回短时有效的云端缓存链接。
  - 未命中缓存时返回 `download.zhuoyusmart.top/api/...` 实时受控下载链接。
- 前端文件管理器只显示业务动作：
  - 命中缓存显示 `高速下载`。
  - 未命中缓存显示 `下载`。
  - 不在主界面展示复杂策略说明。
- 新增 105 演示项目云端缓存脚本：
  - `scripts/dev/remote-demo3-cache-105-showcase.sh`
  - 默认缓存目录为 `/srv/datahub-download-cache/files`。
  - 默认最大缓存容量为 20GB。
  - 当前已缓存 105 的代表模型 `fileId=3813`，用于外出演示高速下载。
- 修复启动脚本：
  - `/Users/vc/.zhuoyu-delivery/start-datahub-nas-minio.sh`
  - 后端重启时会自动注入远程下载配置，避免配置丢失。

## 3. 关键验证

```text
后端构建 PASS
前端构建 PASS（仅既有 Vite chunk warning）
后端健康检查 PASS {"status":"UP"}
REMOTE-DEMO-2 下载回归 PASS=15 FAIL=0
Phase2 Batch4 file-access 回归（503/506） PASS=18 FAIL=0
git diff --check PASS
```

云端缓存命中验证：

```text
fileId=3813
recommendedDownloadMethod=CLOUD_CACHE_DOWNLOAD
downloadProxyMode=CLOUD_EDGE_CACHE
cloudCacheHit=true
Range 下载返回 206
X-Delivery-Cloud-Cache=HIT
```

未命中缓存的大文件验证：

```text
fileId=77014
cloudCacheHit=false
下载链接走 https://download.zhuoyusmart.top/api/data-steward/assets/file-access/{ticket}
```

## 4. 边界确认

- 未开放免登录下载。
- 未公开真实 NAS 路径。
- 未公开 bucket / object key。
- 未公开签名密钥。
- 未移动、删除、重命名、覆盖真实 NAS 文件。
- 未把云端缓存伪装成对象存储主链路。
- 未改变文件预览、对象化、Glandar Viewer 主链路。

## 5. 当前状态

- 后端保持运行：`http://127.0.0.1:8080`
- 前端代码已构建通过；如需预览，继续使用 `http://127.0.0.1:5173`
- 云端缓存中已有一个 105 代表模型，可用于验证 `高速下载`。

## 6. 后续建议

- 把 105 中常用于客户演示的模型、PDF、压缩包按 20GB 上限逐步加入云端缓存。
- 不建议把所有文件都缓存到云服务器；云服务器空间有限，缓存应服务“外出演示常用文件”。
- 若未来外出下载人数变多，再升级为正式缓存任务中心和自动淘汰策略。
