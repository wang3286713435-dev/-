# 卓羽模型轻量化工作台

这个运行包把 Mac IFC 转换、模型列表、Viewer 预览和分享放在一个独立面板中。预览复用统一 Viewer 0.4.0（构建标识 `a970f786a7007ddf`），模型文件由浏览器从私有 COS 下载。DataHub 负责员工身份和项目视点。

## 在已有转换 Mac 上启动

1. 完整解压，保留 `apps` 和 `scripts` 两个目录的相对位置。
2. 启动原有 Docker 引擎。此包使用现有 Apple Silicon Mac 上的两枚固定转换镜像。换到新 Mac 时，需要先载入相同镜像，启动器会检查并给出缺失的镜像摘要。首次运行需要 Python 3.12 或 uv，以及 Python 依赖安装源或已缓存依赖。
3. 配置私有 COS 和 DataHub。启动器从 `~/Library/Application Support/Zhuoyu/viewer-panel/panel.env` 读取配置。文件权限设为 `600`，每行填写一个 `KEY=value`，路径可含空格，使用字面值。下面是已有广州预览桶的配置示例，第一行应指向本机获准使用的凭据文件。
4. 双击 `apps/viewer-panel/start-panel.command`。在浏览器打开终端显示的地址，默认是 `http://127.0.0.1:18783/`。保持终端开启即可接受转换任务，按 Control-C 停止。

```properties
VIEWER_COS_CREDENTIALS_FILE=~/.zhuoyu-delivery/file-delivery-cos.properties
VIEWER_COS_BUCKET=zhuoyu-viewer-preview-1410265976
VIEWER_COS_REGION=ap-guangzhou
VIEWER_DATAHUB_URL=http://127.0.0.1:8080
```

本机地址可检查面板启动。要用正式员工账号登录，浏览器须通过 DataHub 已认可的来源访问面板，当前正式服务会拒绝直接从本机地址提交的登录。正式接入可在现有员工域名下单独挂载 `/viewer-panel/`。运行包也支持连接已允许本机来源的开发 DataHub。详见 [员工登录与项目视点](DATAHUB.md)。

## 使用面板

员工登录后，把一个或多个 IFC 拖入面板，或点击“选择文件”。面板依次显示等待转换、正在轻量化、上传至云端和可预览。Mac 同时转换一个模型，可继续接收后续任务。

- **预览**打开该模型的 Viewer。浏览器从 COS 读取几何，并按构件加载详细属性。
- **分享**位于每行右侧。模型就绪时已自动生成一个 7 天链接。打开浮窗即可复制现有链接，也可勾选二维码供微信扫描。
- **新建链接**可选择 1 至 30 天，以及是否生成二维码。同一模型可有多个同时有效的分享。比如模型只剩 3 天，即使选择 7 天，新链接也会在 3 天后随模型到期。
- **重复导入**按员工、项目和文件内容识别。保留期内，即使改了文件名，再次导入同一内容也会回到原模型及现有链接。
- **模型保留期**从转换完成并成功上传时起算 30 天。原始 IFC 和轻量化文件仅在任务执行期间暂存于 Mac，成功或失败时清理。面板持久保存模型名称、状态、文件摘要、到期时间和分享记录，供列表、复用与到期回收使用。

## 独立分享服务

默认使用面板自身的地址生成分享，适合在同一已配置的站点检查流程。本机回环地址只在本机可用。要让外部访客访问，或让已转换模型在 Mac 关机后仍能打开，可在常在线的 HTTPS 站点运行随包的 `public_share.py`。它只负责校验分享和发出 COS 短时读取地址。文件仍由 COS 直接传给访客。

1. 在员工端设置 `VIEWER_SHARE_ORIGIN` 为实际分享域名，两个服务使用相同的 `VIEWER_PANEL_PREFIX`。例如员工域名与分享域名均挂 `/viewer-panel`。反向代理应保留这个路径前缀。
2. Mac 首次启动时会在状态目录创建 `share.key`。给只读服务器安全配置相同的密钥，以 `VIEWER_SHARE_KEY_FILE` 指定其路径。文件须由运行用户独占读取。两个进程都可以使用管理员预先生成的相同密钥。已发链接依赖该密钥，须随状态目录妥善保存。
3. 在只读服务器安装 `requirements.txt`、执行 `python build_viewer.py` 装配本地 Viewer，再运行 `python public_share.py`。只读进程默认监听 `127.0.0.1:18784`，只需获取本面板 COS 对象的权限，无需 IFC、Docker、Mac 的模型目录、SQLite 或公司员工凭据。
4. 配好 COS 对浏览器实际域名的跨域读取。反向代理访问日志应省略分享 URL 查询串。以全新浏览器会话打开完整的 `?share=…` 链接并点选一个构件，即可检查访客链路。

面板运行时每分钟检查到期模型并回收其 COS 对象。部署时为 `viewer-preview/panel/` 启用随包的 30 天 COS 生命周期规则，Mac 离线时也由桶执行清理。过期授权立即失效，COS 物理删除按其任务调度执行。详见 [COS 配置与清理](COS.md)。

## 可调配置

| 配置项 | 用途 |
| --- | --- |
| `VIEWER_PANEL_ORIGIN` | 员工浏览器的真实来源，如已批准的 HTTPS 员工域名。只填写协议和主机 |
| `VIEWER_PANEL_PREFIX` | 挂载子路径，如 `/viewer-panel`。默认根路径 |
| `VIEWER_DATAHUB_PROJECT_ID` | 视点对应的实际 DataHub 项目。须有项目成员资格和已登记的模型来源。留空时仍可独立预览和分享 |
| `VIEWER_PANEL_STATE` | 本机元数据与任务暂存目录，默认位于 `~/Library/Application Support/Zhuoyu/viewer-panel` |
| `VIEWER_MAX_IFC_BYTES` | 单次 IFC 上传的字节上限，默认 2 GiB。部署代理的请求大小和超时需与之匹配 |
| `VIEWER_PANEL_PORT` / `VIEWER_SHARE_PORT` | 转换服务与只读分享服务的本机监听端口 |
| `VIEWER_SHARE_ORIGIN` / `VIEWER_SHARE_KEY_FILE` | 外部分享来源及私有签名文件 |

## 自检与重新打包

从 `apps/viewer-panel` 运行以下命令。默认测试使用临时目录与测试存储。

```sh
.venv/bin/python build_viewer.py
.venv/bin/python -m unittest discover -s tests -p 'test_*.py'
.venv/bin/python package_panel.py /tmp/standalone-viewer-panel.zip
.venv/bin/python package_panel.py --verify /tmp/standalone-viewer-panel.zip
```

显式设置 `VIEWER_PANEL_TEST_DOCKER=1` 会启用真实 Mac 转换用例。另加 `VIEWER_PANEL_TEST_COS=1` 并配置专用桶后，会上传包内的合成 IFC 转换结果、读取并核对资源，再删除本次测试对象。包内同时提供桌面和手机浏览器测试。正式员工视点的最终验收需要真实项目的一份已准入模型，步骤见 DataHub 接入说明。
