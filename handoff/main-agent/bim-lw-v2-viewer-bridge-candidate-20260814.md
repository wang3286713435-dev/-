# BIM-LW V2 READY 三端 Viewer 桥接候选交接

## 裁决

`GO_FOR_INTEGRATION / NOT_RELEASED`

本候选将 BIM-LW V2 `VISUAL` READY 作为 DataHub、Collab 和移动端共同的轻量化读取来源。首个正式 READY 模型 `505/74/18497/73341/61964/11458` 已在隔离 MySQL 8.4、一次性 MinIO 和真实浏览器中完成三端接线验收；正式 `8080`、正式数据库、正式 MinIO 和 BIM Worker 均未改动。

## 基线与提交

- 基线：`8d3a37a8a56c8fc989047b21d48c30fe10c4d290`
- 实现/测试 HEAD：`9fd7bb2eaf9770a8daad0b231be2c8e18fb346c3`
- 分支：`codex/bim-lw-v2-viewer-bridge-20260813`
- V96 SQL SHA-256：`9ddfc906f33d07d285e88b81a99c68cf7410d9f9b822558d352fb86a549dd613`
- 统一 JAR SHA-256：`9d37a986aa9e4cf7d1bdf6fd17b4e74c654c5a51e8524f5cc673265d30eb4192`
- DataHub dist 指纹：`c8a2999857c2389971631a30c785769fe860c8d67f8e4f5351565bcc32aae311`
- Collab dist 指纹：`ed276500a40386cf146a83fa416f92909f60af5abe2908a282c12f8a85273be5`

提交顺序：

1. `f81e9734`：冻结 V2 Viewer 桥接设计。
2. `b5aac4b7 -> f250aba8 -> 36b4cd1b`：真实 Fragments 爆炸与构件级滚轮缩放。
3. `18cbc6e5 -> cfc7c6d5 -> 33c23789`：V96、共享服务/契约与三端入口。
4. `076c1ad9 -> 2c09a027 -> a17b3557`：真实 Job 1、精确对象版本和安全读取门禁。
5. `001be82c -> 1d294b10 -> 861a2924 -> 60b81415 -> 9d189428`：跨域隔离 Viewer、一次性 MessageChannel 和浏览器宿主。
6. `9a9f12f3`：稳定最终能力交接测试。
7. `9fd7bb2e`：将能力传递收紧为已校验的精确 `targetOrigin`，并覆盖 iframe 被导航到非预期 origin 时不传递端口/票据。

中间诊断提交只增强隔离门禁，不改变公开契约或正式运行边界。

## 已实现能力

- V96 新增一次性 Viewer launch、15 分钟短会话及陈旧 remote binding 维护台账。
- DataHub、Collab、移动端共享同一应用服务、V2 READY pointer、8 个业务槽位和独立 manifest。
- 三端分别使用自己的登录会话签发；Viewer 内容阶段只携带 `X-Zhuoyu-BIM-Viewer-Session`，不复用 Web Cookie、Bearer 或移动长期 token。
- 每次目录、构件和内容读取都复核账号、项目、`BIM:VIEW_LIGHTWEIGHT:PROJECT`、模型/文件/revision/source object version、READY epoch、8+1 完整性和对象 checksum/size。
- launch code 60 秒且只能兑换一次；项目撤权、revision/READY 漂移、对象失效、会话过期均关闭失败。
- artifact handle、cursor 和 session 均为 opaque；DTO 不返回数据库 ID、NAS/MinIO 定位、bucket、object key 或永久签名地址。
- HEAD、完整 GET 和单区间 Range 直接下推到精确 MinIO object version；越界/多区间返回稳定 416。
- Viewer 使用独立 `viewer.zhuoyusmart.top` origin、无父站 Cookie；敏感 bootstrap 仅通过校验父 origin 的一次性 `MessageChannel` 传递。
- Fragments Worker 由 Viewer origin 无凭据读取后创建临时 Blob URL；卸载时释放。
- `zoomToCursor=true`，near/far/minDistance 随相机距离与模型对角线动态计算，并使用 2% 阈值抑制无效 projection 更新。

## 路由与契约

三端根路径分别为：

- `/api/data-steward/projects/{projectId}/bim-lw`
- `/api/collaboration/projects/{projectId}/bim-lw`
- `/api/mobile/v1/projects/{projectId}/bim-lw`

每个 surface 均冻结 7 个操作：READY 分页、启动码签发、启动码兑换、8+1 目录、构件分页、artifact GET、artifact HEAD。共享 TypeScript 契约在 `packages/platform-contracts`，21 个 operation id 已由 OpenAPI 锁定。

稳定错误码：

- `BIM_LW_VIEWER_NOT_READY`
- `BIM_LW_VIEWER_SOURCE_CHANGED`
- `BIM_LW_VIEWER_LAUNCH_INVALID`
- `BIM_LW_VIEWER_SESSION_INVALID`
- `BIM_LW_VIEWER_ARTIFACT_UNAVAILABLE`
- `BIM_LW_VIEWER_ARTIFACT_NOT_FOUND`
- `BIM_LW_VIEWER_RANGE_NOT_SATISFIABLE`
- `BIM_LW_VIEWER_COMPONENT_QUERY_INVALID`
- `BIM_LW_VIEWER_READY_MODEL_QUERY_INVALID`

## 验证证据

- 全后端 clean package：`2998` tests，`0` failures，`0` errors，`129` 条环境条件跳过。
- MySQL 8.4：fresh `V1->V96`、upgrade `V95->V96`、陈旧 binding 幂等/回滚/并发，共 `6/6`，`skipped=0`。
- `packages/platform-contracts`：`61/61`。
- DataHub：`108/108`，typecheck 与 production build 通过。
- Collab：`438/438`，typecheck 与 production build 通过。
- 共享 Viewer runtime：`11/11`，包含 iframe 导航到错误 origin 时能力不转移的回归门禁。
- 18184 + 一次性 MySQL/MinIO + 真实 Job 1 READY：`PASS=15 / FAIL=0`；其中真实浏览器三端子门禁 `PASS=3 / FAIL=0`。
- 三端真实浏览器：桌面 DataHub、桌面 Collab、390x844 移动窄屏均非空，5667 构件可见，console error/warn 为 0。
- 浏览器像素门禁：DataHub/Collab/移动 quantized colors 分别 `169/170/134`，luminance deviation 均大于 `26`。
- 全貌相机：distance `116.267824`、near `0.290670`；构件滚轮缩放后 distance `51.172570`、near `0.127931`，projection update `2`。
- 更深构件近景专项已证明 distance `0.371966`、near `0.000930`，构件选择 `5ms`，无近裁剪切除。
- 独立终审：`P0=0 / P1=0`；原跨域能力转移风险已由精确 `targetOrigin` 与错误 origin 回归测试关闭。

证据目录：

- `/Users/vc/.zhuoyu-delivery/acceptance/bim-lw-v2-viewer-bridge-20260814-final-exact-origin/browser-summary.json`
- 同目录包含三端整页截图和 canvas 截图。

## 正式环境与功能开关

隔离脚本核验正式 `8080` 的 PID/JAR/health 前后不变。候选默认值继续为：

- `DELIVERY_BIM_LW_VIEWER_ENABLED=false`
- `DELIVERY_BIM_LW_WORKER_ENABLED=false`
- `DELIVERY_BIM_LW_RETRY_ENABLED=false`
- `DELIVERY_BIM_LW_REMOTE_GATEWAY_ENABLED=false`
- `DELIVERY_BIM_LW_SUBMISSION_ENABLED=false`
- `DELIVERY_BIM_LW_STALE_BINDING_MAINTENANCE_ENABLED=false`

本批没有提交第二个模型，没有入队、领取、转换或上传新产物，也没有执行陈旧 binding 正式维护。

## 正式发布剩余门禁

1. 以正式 V95 数据备份克隆执行 V95→V96 和 Flyway validate，记录迁移前后指纹与回滚入口。
2. 部署独立 `https://viewer.zhuoyusmart.top/bim-viewer.html` 静态包，完成 DNS/TLS、`frame-ancestors`、`connect-src`、no-store、Worker MIME 和跨域策略验收；不得改用 DataHub/Collab 同源承载。
3. 备份正式 JAR、LaunchAgent 和 DataHub/Collab 静态包，构建不可变统一制品。
4. 先仅开启 `DELIVERY_BIM_LW_VIEWER_ENABLED` 与三端前端 build flag，对 Job 1 做小范围灰度；Worker/Retry/Gateway/Submission 必须继续关闭。
5. 正式验证三端自身会话、Range 206、跨项目、撤权、READY 漂移和移动窄屏后，才能称为公网可预览。

未经用户新的正式发布批准，本候选不得迁移 V96、切换 8080、更新静态站或打开 Viewer。
