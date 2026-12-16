# Viewer 统一基线与轻量化临时预览运维交接手册（v0.4.2 · 2026-12-16）

> 本文件替代随旧工作区 `a31f` 清理丢失的 `viewer-lightweight-pipeline-handoff-20261209.md`，仅记录经验证的仓库结构、构建契约、脱敏线上拓扑与标准发布流程，**不包含任何分享 Token、账号密码或 COS 密钥**。

---

## 1. 权威开发工作区与 Git 基线

- **唯一权威工作区路径**：`/Users/vc/.zhuoyu-delivery/worktrees/collab-viewer040-baseline-20261209`
- **主发布分支**：`release/main-202612`（远程 `origin`：`git@github.com:wang3286713435-dev/-.git`）
- **历史里程碑标签**：
  - `viewer-v0.4.0-unified-20261210`（Viewer 与 Collab 统一核心基线）
  - `viewer-v0.4.1-ux-20261210`（工程优先详情、精简文案、克制 Logo、响应式/微动画与全链路热更新）
  - `viewer-v0.4.2-perf-20261216`（基线提交 `97f6ecea8`：Web Crypto 硬件 SHA-256、Worker 并发/缓存、IndexedDB 清单与构件索引缓存、`_host/` 不可变预压缩壳与 Nginx HTTP/2）
- **核心契约与指纹**：
  - 共享核心包：`packages/bim-viewer-runtime`
  - 当前共享核心树哈希（`coreTreeSha256`）：`ec5dbe95f0ddf8aa5b199c2fdecd486d00ecd228663a1c4ba72b45abe56f24c7`
  - 当前共享宿主静态壳哈希（`hostTreeSha256`）：`bf2697c7a3102e458ea0a1607a197714d7f5fc8249d853d8281e1ef08075aa31`
  - 通道契约文件 `packages/bim-viewer-runtime/src/viewer-bootstrap-channel.mjs` SHA-256（锁定不变）：`42e8761fe73ce98c5900c708c855d964c5ee331a0282c75550bc4e6e3cb8f462`
  - Fragments Worker `fragments-worker.mjs` SHA-256（锁定不变）：`b943c3bfd31793b9fdac0a2eca94176447d44624173b51c60bcb45834e62050b`

---

## 2. v0.4.1 / v0.4.2 前端架构与性能核心模块

- **品牌标识内联**：`packages/bim-viewer-runtime/src/viewer-brand-logo.mjs` 将 32×32 RGBA 公司 Logo 以 `data:image/png;base64,...` 方式内联，兼容严格 CSP（无需额外外链图片或改动 11 资产清单），在 `viewer-shell.mjs` + `viewer-toolbar.css` 的标题栏左侧以 `24×24px`（移动端 `20×20px`）图标配合细竖线展示。
- **工程属性优先详情**：`packages/bim-viewer-runtime/src/viewer-engineering-details.mjs` + `packages/bim-viewer-runtime/src/viewer-component-panels.mjs`
  - 自动剥离 Revit 末尾冗余元素 ID（保留原名于技术区与 `title`），将 IFC 类型本地化为中文工程术语（`localizeIfcClass`）。
  - 顶部渲染 Hero 标题 + 分类/专业徽章 + 最多 8 张双栏工程摘要卡片（楼层、所属系统、专业模型、规格尺寸、长度/面积/体积、材质构造、族与类型、工程编号、暖通水力参数）。
  - 下方属性集按工程优先级排序并分组折叠；`技术标识与溯源`（`GlobalId`、`localId`、`Worker` / `DataHub` 编码与空间祖先路径）默认折叠收起。
- **精简冗余文案与交互微动画**：
  - `viewer-shell.mjs` / `main.js` / `viewer-fps.css` 移除默认 `.model-kicker`、`固定版本`、`样例快照` 哈希、无系统提示条、色板说明及底部常驻手势提示条；静止/后台且无漫游速度时自动隐藏 FPS 徽章；仅在共享视点分支页显示 `共享视点 · <视点名>`。
  - `style.css` / `viewer-toolbar.css` / `viewer-review-tools.css` / `workers/bim-fragments-worker/viewer-preview/share-host/frontend/assets/*.css` 统一毛玻璃浮层、折叠组旋转指示、移动端底部胶囊拖拽条与 `env(safe-area-inset-bottom)` 安全区适配，并遵守 `prefers-reduced-motion`。
- **v0.4.2 启动与刷新性能优化**：
  - **Web Crypto 硬件 SHA-256**（`packages/bim-viewer-runtime/src/viewer-sha256.mjs`）：≥64 KiB 大载荷（`model.frag`、`fragments-worker.mjs`、大体积 `manifest.json`、构件索引与关系 JSON）走浏览器原生 `crypto.subtle.digest('SHA-256', ...)` 硬件加速，<64 KiB 保持微任务同帧计算并保留 `@noble/hashes` 回退。
  - **Worker HTTP 缓存复用与并发初始化**：`viewer-worker-url.mjs` 对 `/_code/<64hex>/` 内容寻址 Worker 启用 `cache: 'default'` 复用 Nginx `immutable` 缓存（非内容寻址路径维持 `no-store`）；`main.js` `init()` 将 `createViewerWorkerUrl()` 与 `viewerRequest()` 并发启动。
  - **清单/目录/摘要 IndexedDB SHA-256 持久化缓存**：`viewer-geometry-cache.mjs`（默认上限提升至 `128 MiB / 64 entries` 且支持仅 SHA-256 绑定条目）在 `federation.json`（始终 `no-store` 鉴权）校验通过后，将 `manifest.json`、`component-index.json`、`relations.json` 与 `properties.json` 纳入 IndexedDB 本地校验复用，二次刷新零网络下载上述 COS 资源。
  - **宿主静态壳与 HTTP/2**：`workers/bim-fragments-worker/viewer-preview/share-host/build-share-host.mjs` 与 `frontend/index.html` 将 10 个宿主 JS/CSS 产出到预压缩的 `/_host/<hostTreeSha256>/` 不可变目录并加入 `modulepreload`；Nginx 开启 `listen 443 ssl http2;`。
- **共享宿主构建参数**：`workers/bim-fragments-worker/viewer-preview/share-host/build-share-host.mjs` 新增 `--no-review`（禁用视点/团队登录组件）与 `--system-overlay`（启用 `sampleFederationSystemOverlay`）。

---

## 3. 线上运行中临时预览服务清单（`134.175.238.186`）

> 域名统一为 `https://viewer-preview.zhuoyusmart.top/p/<share-id>/`（已启用 `HTTP/2` 及 `_code/`、`_host/` `immutable` 预压缩静态托管）。服务器配置与数据库热更新前备份位于 `/root/viewer-ux-hotupdate-backup-20261210/` 与 `/root/nginx-backup-v042-20261216/`。

### 3.1 高频束流测试大厅多专业叠图（`beam-hall-overlay-20261209-c8c3f8ac`）

- **到期时间**：`exp=1797998255`（`2026-12-23 11:57:35 +08:00`）
- **模型形态**：2 专业叠图（`S` 土建 + `AXIS2425` 24-25 轴），启用团队账号、共享视点分支与 COS 重定向。
- **端口与 systemd 单元**：
  - Origin (`127.0.0.1:15465`)：`zhuoyu-viewer-overlay-20261209-c8c3f8ac-origin.service`
  - Gateway (`127.0.0.1:15466`)：`zhuoyu-viewer-overlay-20261209-c8c3f8ac-gateway.service`
  - Branch Worker：`zhuoyu-viewer-overlay-20261209-c8c3f8ac-branch-worker.service`
- **当前运行版本**：`unified-runtime/20261210-2aa36e0b/viewer-v042`（通过 `70-perf-v042.conf` drop-in 挂载 v0.4.2）
- **Nginx 静态片段**：`/etc/nginx/snippets/beam-hall-overlay-20261209-c8c3f8ac.conf`，静态目录 `/var/www/zhuoyu-viewer-code/beam-hall-overlay-20261209-c8c3f8ac/{ec5dbe95...,host/bf2697c7...}/`

### 3.2 高频束流测试大厅 MEP 单模型（`beam-hall-mep-20261204-qac8ln`）

- **到期时间**：`exp=1797523840`（`2026-12-18 00:10:40 +08:00`）
- **模型形态**：单模型（`key: mep`），启用团队账号、共享视点分支与 COS 重定向。
- **端口与 systemd 单元**：
  - Origin (`127.0.0.1:15463`)：`zhuoyu-viewer-beamhall-20261204-origin.service`
  - Gateway (`127.0.0.1:15464`)：`zhuoyu-viewer-beamhall-20261204-gateway.service`
  - Branch Worker：`zhuoyu-viewer-beamhall-20261204-branch-worker.service`
- **当前运行版本**：`branch-runtime/20261210-2aa36e0b/viewer-v042`（通过 `80-perf-v042.conf` drop-in 挂载 v0.4.2）
- **运维注意点**：该单模型沿用 `47523cfda119f6d5` 兼容单成员 `federation.json`（`1 <= len(members) <= 12`）的 `serve-federation-preview.py`，切勿直接替换为要求 `>= 2` 成员的脚本。
- **Nginx 静态片段**：`/etc/nginx/snippets/beam-hall-mep-20261204-qac8ln-code-ec5dbe95f0ddf8aa5b199c2fdecd486d00ecd228663a1c4ba72b45abe56f24c7.conf`

### 3.3 福城南 4 专业总图（`fcn-20261109-f82a1887ff9b`）

- **到期时间**：`exp=1799132972`（`2027-01-05 15:09:32 +08:00`）
- **模型形态**：4 专业叠图（`S`、`A`、`B2MEP`、`B1MEP`），只读分享（构建参数 `--no-review --system-overlay`）。
- **端口与 systemd 单元**：
  - Origin (`127.0.0.1:15461`)：`zhuoyu-viewer-fcn-20261109-origin.service`
  - Gateway (`127.0.0.1:15462`)：`zhuoyu-viewer-fcn-20261109-gateway.service`
- **当前运行版本**：`updates/viewer-perf-v042/viewer`（通过 `96-perf-v042.conf` drop-in 仅替换 `--dist` 为 v0.4.2，保留 `--ifc-system-overlay-dir` 与 `--ifc-system-overlay-sha256`；Gateway 保留 `--enable-fcn-system-overlay`）
- **Nginx 静态片段**：`/etc/nginx/snippets/fcn-20261109-f82a1887ff9b-code-ec5dbe95f0ddf8aa5b199c2fdecd486d00ecd228663a1c4ba72b45abe56f24c7.conf`

### 3.4 高频束流测试大厅叠图（新版 S6 · `beam-hall-overlay-20261211-7ed705b1`）

- **到期时间**：`exp=1798528163`（`2026-12-29 15:09:23 +08:00`，14 天独立有效期）
- **模型形态**：2 专业自动对齐叠图，共 **41,149** 构件（`17.44 MB`）：
  - `S`（`高频束流测试大厅｜结构 S`）：新版 `_S(6).ifc`（11,975 构件，2.74 MB，`MAC_NATIVE_PREVIEW`）
  - `AXIS2425`（`高频束流测试大厅｜24-25轴（建筑+机电）`）：29,174 构件（14.70 MB，源对齐平移 `[278.50622, -9.14887, 48.699]`）
- **功能配置**：新版 Viewer `v0.4.2`（`coreTreeSha256: ec5dbe95f0ddf8aa5b199c2fdecd486d00ecd228663a1c4ba72b45abe56f24c7`、`hostTreeSha256: bf2697c7a3102e458ea0a1607a197714d7f5fc8249d853d8281e1ef08075aa31`）、团队账号（`zhuoyu-01`–`zhuoyu-05` 独立数据库作用域）、共享视点分支与 COS 12 对象加速。
- **端口与 systemd 单元**：
  - Origin (`127.0.0.1:15467`)：`zhuoyu-viewer-beam-hall-overlay-20261211-7ed705b1-origin.service`
  - Gateway (`127.0.0.1:15468`)：`zhuoyu-viewer-beam-hall-overlay-20261211-7ed705b1-gateway.service`
  - Branch Worker：`zhuoyu-viewer-beam-hall-overlay-20261211-7ed705b1-branch-worker.service`
  - COS 定时任务：`zhuoyu-viewer-beam-hall-overlay-20261211-7ed705b1-branch-cos-{sync,expiry}.timer`
- **Nginx 静态片段**：`/etc/nginx/snippets/beam-hall-overlay-20261211-7ed705b1.conf`，静态目录 `/var/www/zhuoyu-viewer-code/beam-hall-overlay-20261211-7ed705b1/{ec5dbe95...,host/bf2697c7...}/`

---

## 4. 标准本地校验与发布流程

1. **核心、Collab 与共享宿主校验**：
   - `npm --prefix packages/bim-viewer-runtime run verify:collab-sync`
   - `node --test packages/bim-viewer-runtime/test/viewer-component-panels.test.mjs packages/bim-viewer-runtime/test/viewer-engineering-details.test.mjs packages/bim-viewer-runtime/test/viewer-unified-regressions.test.mjs packages/bim-viewer-runtime/test/viewer-toolbar-shell.test.mjs packages/bim-viewer-runtime/test/viewer-fps.test.mjs packages/bim-viewer-runtime/test/viewer-navigation-preference.test.mjs packages/bim-viewer-runtime/test/viewer-access-validity.test.mjs packages/bim-viewer-runtime/test/verify-collab-viewer-sync.test.mjs`
   - `npm --prefix collaboration-frontend run typecheck` 与 `npm --prefix collaboration-frontend test -- --run`
   - `python3 -m unittest discover -s workers/bim-fragments-worker/viewer-preview/share-host/backend -p 'test_*.py'`
   - `node --test workers/bim-fragments-worker/viewer-preview/share-host/tests/branch-views.test.mjs workers/bim-fragments-worker/viewer-preview/share-host/tests/build-share-host.test.mjs workers/bim-fragments-worker/viewer-preview/share-host/geometry/clipping.test.cjs`
   - `python3 -m unittest scripts/dev/mobile-ifc-preview/test_temporary_share.py`
2. **共享宿主打包构建**：
   - 使用 `node workers/bim-fragments-worker/viewer-preview/share-host/build-share-host.mjs` 分别按各链接的 `--mode`、`--title`、`--project-id`、`--share-id` 及可选参数（`--geometry-unit`、`--no-review`、`--system-overlay`）生成不可变产物与 `static-locations.conf`。
3. **热更新原则**：
   - 先备份 Nginx 与 systemd 配置及 `review.sqlite3`。
   - 先上传新 `_code/<treeSha>/` 至 `/var/www/zhuoyu-viewer-code/<shareId>/<treeSha>/` 并执行 `nginx -t && systemctl reload nginx`，再更新 systemd drop-in 并重启对应服务，避免切换瞬间静态资源 404。
   - 保留原 `private/gateway.json`、`private/redirects.json`、`private/review-config.json`、`private/branch-cos/` 及持久化 `review.sqlite3`。
