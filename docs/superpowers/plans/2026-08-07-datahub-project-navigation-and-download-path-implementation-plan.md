# DataHub 项目导航与大文件下载链路实施计划

日期：2026-08-07

批次：`DATAHUB-NAV-DOWNLOAD-1`

状态：书面规格已确认，待按本计划实施、验证和受控发布

设计基线：`5f3e9bfe0f817a7f8256e29e5b25f64214ded87c`

设计文档：`docs/superpowers/specs/2026-08-07-datahub-project-navigation-and-download-path-design.md`

## 1. 交付目标

1. 项目卡片仅由主鼠标键进入文件管理，右键和 `Shift+F10` 进入项目详情。
2. 项目工作区默认收起桌面左侧导航，左边缘悬停或键盘聚焦时以覆盖层展开；返回项目列表自动恢复常驻导航。
3. 下载不再打开 `about:blank`，预览保持独立窗口；大文件继续走 `download.zhuoyusmart.top`。
4. 修复下载域名失效上游，保留 Range、流式传输与浏览器附件下载，不配置平台代理限速。
5. 用真实对象化大文件验证完整下载、Range、大小、checksum 和公网吞吐。

本批不修改 Flyway、数据库业务数据、MinIO 对象、NAS 原文件、对象化 Worker 或后端 JAR。

## 2. 基线与保护边界

- 开始实施前重新记录 main SHA 和工作区；不得纳入 `handoff/test-agent/**`、`.superpowers/**` 或其他并行现场。
- 前端产品修改仅限 `frontend/**`，测试先行，使用精确暂存。
- 正式 Nginx 仅修改下载站点的 API 上游，操作前保存配置与可执行回滚脚本。
- DataHub 静态发布使用干净 worktree 构建，保存现有静态目录和独立回滚脚本后原子切换。
- 正式 `8080`、Flyway、数据库、MinIO 和 Worker 在发布前后必须保持指纹一致。

## 3. 实施顺序

### NAV-1 项目卡片事件边界

1. 先扩展 `projectCardNavigation.test.ts`，要求模板使用 `@click.left` 和 `@contextmenu.stop.prevent`。
2. 运行聚焦测试并确认按当前实现失败。
3. 最小修改项目卡片事件修饰符，保持唯一 `resolveProjectCardRoute` 路由映射。
4. 验证左键 `tab=files`、右键/键盘/详情按钮 `tab=dashboard`。

### NAV-2 路由感知侧栏

1. 新增纯逻辑测试，冻结“项目上下文路由收起、平台首页展开、移动端不启用桌面覆盖层”。
2. 新增路由到侧栏模式的纯函数，不在组件中散落路由判断。
3. 为项目工作区增加桌面左边缘可聚焦触发区；悬停/聚焦临时展开，离开/失焦收起。
4. CSS 仅动画 `transform` 和 `opacity`，项目内容不随临时展开位移；现有移动抽屉保持不变。
5. 路由返回项目列表时清除临时展开状态。

### DL-1 无空白页下载通道

1. 新增下载启动器单测，确认下载不调用 `window.open`，而是创建隐藏 iframe 并按时清理。
2. 预览测试继续要求独立窗口，失败时关闭临时预览窗口。
3. 将文件浏览器和项目详情页的 DOWNLOAD 分支统一调用下载启动器；PREVIEW 保持既有安全窗口逻辑。
4. 票据和下载 URL 不写入可见页面、控制台或持久存储。

### DL-2 下载网关

1. 只读复核正式下载 Nginx 当前配置、上游健康和错误日志阶段。
2. 备份下载站点配置，创建独立 `rollback.sh`。
3. 将下载 API 上游切换到与 DataHub 相同的稳定反向隧道入口；保留 buffering off、Range 和长超时，不增加 `limit_rate`。
4. 执行 `nginx -t` 后 reload；健康或下载门禁失败立即恢复旧配置。

### REL-1 前端验证与发布

1. 运行前端聚焦测试、全量测试、`typecheck` 和生产构建。
2. 在 1440、1280、390 px 视口验证项目卡片、侧栏、文件页和下载交互无重叠。
3. 从干净精确提交构建 DataHub 静态包，记录文件清单与 SHA-256。
4. 备份正式静态目录并原子切换；公网验证失败立即回滚。

## 4. 大文件验收

选择一份超过 50 MiB、拥有可读 active object version 的正式对象化文件，仅通过受控票据验证：

1. 下载域名健康与完整文件下载；
2. `Range: bytes=0-1048575` 返回 `206` 和正确 `Content-Range`；
3. 完整文件大小和 SHA-256 与权威对象版本一致；
4. 浏览器不出现 `about:blank`；
5. 记录公网持续吞吐，目标不低于 `10 Mbps`；若物理上行不足，证明 Nginx 无平台限速并如实记录实际值；
6. 内网分域 DNS/TLS 未具备时明确标记 `NOT_PROVISIONED`，不得以公网绕行冒充内网全速。

## 5. 完成门禁

- 项目左键、右键、键盘和详情按钮行为全部通过；
- 项目路由自动收起、平台首页自动展开、左边缘展开和移动抽屉回归通过；
- 下载不创建新窗口，预览行为不回归；
- 大文件完整下载、Range、大小和 checksum 通过；
- `download.zhuoyusmart.top` 生效配置不含旧失效上游和 `limit_rate`；
- 正式 DataHub 静态包可独立回滚；
- 正式 `8080`、Flyway、数据库、MinIO 和对象化 Worker 指纹无漂移。
