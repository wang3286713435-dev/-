# BIM-LW V2 三端 Viewer 接线设计

## 1. 目标

将 main-owned BIM-LW V2 `VISUAL` READY 产物作为 DataHub、Collab 和小程序唯一的轻量化读取来源。首个模型沿用既有身份：项目、模型、文件、revision、源对象版本和 READY artifact set 必须全量一致。

本批只建立候选接线与隔离验收，不发布正式环境，不开启 Worker、Retry、Remote Gateway 或 Submission，也不提交第二个模型。

## 2. 权威关系

- 模型、文件、revision 和源对象版本继续复用统一 DataHub 台账。
- 轻量化状态只读取 `visualization_bim_lw_ready_pointers` 指向的 V2 READY artifact set。
- 8 个业务槽位和独立 manifest 继续引用 `data_storage_objects`，不复制对象坐标。
- 三端只调用同一 Viewer application service；各端只在签发和兑换阶段使用自己的登录会话，不互换 Cookie 或 token。
- 旧 `visualization_lightweight_jobs` 只服务尚无任何 V2 READY 记录的历史模型。只要 V2 scope 已存在但不完整，必须关闭失败，禁止静默回退。

## 3. 会话与路由

新增 V2 专用持久化台账：

- `visualization_bim_lw_viewer_launches`：保存启动码摘要，默认 60 秒，只能消费一次。
- `visualization_bim_lw_viewer_sessions`：保存会话摘要、用户、项目、模型、文件、revision、源对象版本、artifact set、权限快照和失效时间。

共享路由：

- 内部端签发启动码后通过 JSON body 兑换 Viewer session，启动码不得进入 API URL。
- Viewer session 查询 artifact 目录、构件分页和属性。
- artifact 内容使用 opaque artifact handle 读取，支持 HEAD、完整 GET 和单区间 Range。

父页面从专用 `viewer.zhuoyusmart.top` origin 加载 iframe，并通过精确 `targetOrigin` 的一次性 `MessageChannel` 端口交付 Viewer session；session 不进入 iframe URL、查询参数、fragment、Referer 或访问日志。后续 session 只放在 `X-Zhuoyu-BIM-Viewer-Session` 请求头。专用 Viewer origin 与 DataHub、Collaboration 浏览器存储跨域隔离；Viewer 不读取或携带 DataHub Bearer，Collab Viewer 不携带 workspace token，小程序 WebView 不携带移动长期登录 token。三端 Viewer 都只携带该 15 分钟短会话。API 不返回数据库 ID、NAS 路径、bucket、object key、MinIO versionId 或永久签名地址。

### 3.1 Viewer 嵌入外壳边界（2026-08-15）

- `viewer.zhuoyusmart.top/bim-viewer.html` 是纯 Viewer：只渲染模型工具栏、三维画布以及加载、错误、会话过期等必要状态。
- 纯 Viewer 不渲染公司 Logo、项目名称、平台侧栏、平台顶栏、返回项目按钮或任何 DataHub/Collaboration 导航。
- DataHub 嵌入时只保留 DataHub 自己的一层平台外壳；Collaboration 嵌入时只保留 Collaboration 自己的一层平台外壳；小程序 WebView 只承载纯 Viewer。
- 独立打开 Viewer URL 时同样不显示 Logo 竖栏或平台导航。独立 URL 没有合法父页面会话时，只显示安全错误状态，不回退到带平台外壳的演示页。
- 三端父页面必须直接嵌入专用 Viewer URL，禁止把完整的 Collaboration 模型详情页或 `WorkspaceShell` 再嵌入另一个平台，避免出现双侧栏、双顶栏和重复返回入口。
- Viewer 的平台无关性只作用于视觉外壳；会话、权限、`targetOrigin`、CSP、Range 和逐请求复核继续遵守本规格其他章节。

## 4. 每次请求的安全复核

签发、兑换和每次内容读取都必须重新校验：

1. 用户仍为 ACTIVE，公司账号会话仍有效；
2. 项目仍有效，用户仍有项目访问权；
3. 精确 `BIM:VIEW_LIGHTWEIGHT:PROJECT` 权限仍存在；
4. 模型仍绑定同一项目、文件和 current revision，文件未回收、未隔离且源状态仍有效；
5. READY pointer 仍指向同一源对象版本和 artifact set；
6. artifact set 为 READY、8 个槽位均 VERIFIED、manifest 与投影摘要完整；
7. 存储对象仍为 `OBJECT_STORED`，size/checksum 与台账一致。

撤权、项目停用、revision 变化、READY pointer 前进、对象回收、会话过期或启动码重放均立即失效。

## 5. Range 与 Viewer

- Range 直接下推对象存储 SDK，不允许先下载整份 Fragments 再切片。
- 只接受单区间；合法区间返回 206，多区间或越界返回 416 和正确 `Content-Range`。
- Viewer 首屏只请求几何和必要索引，属性、关系、质量报告和图片按需加载。
- 集成已验收的 Fragments 爆炸修复：按 mesh 世界中心计算位移，模型未加载前禁用爆炸滑块。
- 集成构件级滚轮缩放：`zoomToCursor=true`，按相机到目标距离和模型对角线动态更新 near/far/minDistance，2% 以内变化不重复更新投影。
- 构件尚未完成平台编码时返回 `UNMAPPED`，平台构件 UUID、局部编码和组合定位符保持 `null`，禁止伪造。

## 6. 旧 binding 生命周期

增加受审计、幂等、事务性的 remote binding 收口：只允许把“attempt 已是终态、binding 仍 ACTIVE、lease 已过期、身份和 fencing 信息一致”的 binding 改为 `REVOKED`。非终态、未过期、身份漂移或并发变化一律拒绝，不影响已发布 READY。

该维护动作不由启动过程自动执行；正式环境只在后续单独批准的维护窗口对精确 binding 执行。

## 7. 稳定错误

- `BIM_LW_VIEWER_NOT_READY`
- `BIM_LW_VIEWER_SOURCE_CHANGED`
- `BIM_LW_VIEWER_LAUNCH_INVALID`
- `BIM_LW_VIEWER_SESSION_INVALID`
- `BIM_LW_VIEWER_ARTIFACT_UNAVAILABLE`
- `BIM_LW_VIEWER_ARTIFACT_NOT_FOUND`
- `BIM_LW_VIEWER_RANGE_NOT_SATISFIABLE`
- `BIM_LW_VIEWER_COMPONENT_QUERY_INVALID`
- `BIM_LW_VIEWER_READY_MODEL_QUERY_INVALID`

## 8. 发布边界

候选必须通过 fresh V1->V96、V95->V96、三端权限正反路径、启动码重放、READY 漂移、对象 Range、8+1 完整性、binding 幂等收口和 18184 真实 artifact 读取。正式迁移、正式切包及开放三端入口仍需单独发布批准。

浏览器验收还必须证明：DataHub、Collaboration 和小程序各自最多出现一层平台导航；Viewer iframe 文档中不存在平台 Logo、侧栏、顶栏或返回平台入口；独立 Viewer 只显示工具栏和模型画布。静态截图或绕过真实父页面会话的测试页不能替代该验收。
