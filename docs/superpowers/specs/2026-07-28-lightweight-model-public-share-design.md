# 轻量化模型公开分享设计

日期：2026-07-28

## 1. 目标

员工将已对象化模型加入现有轻量化队列。模型达到真实 `READY` 后，具备项目分享权限的员工可以从文件右键菜单复制一个甲方可直接打开的只读链接。

分享页只展示被分享的单个模型，不要求甲方登录，不开放项目导航、文件下载、源文件、其他版本或其他项目资料。默认有效期 7 天，可提前停止分享。

本批不建立第二套模型、文件、对象或轻量化队列，不替换现有对象化 Worker，也不把 `PLANNED` Provider 表述为已可用。

## 2. 用户交互

模型文件右键菜单按服务端状态显示：

| 状态 | 主操作 | 辅助操作 |
| --- | --- | --- |
| 未对象化 | 未对象化，无法轻量化 | 下载 |
| 无可用 Provider | 暂不支持轻量化 | 查看原因、下载 |
| 可提交 | 加入轻量化队列 | 详情、下载 |
| `QUEUED/RUNNING` | 轻量化中 | 查看状态 |
| `FAILED` | 重新轻量化 | 查看失败原因 |
| `READY` | 打开模型 | 复制分享链接 |
| `READY` 且存在有效分享 | 打开模型 | 复制分享链接、停止分享 |

点击“复制分享链接”时：

1. 后端复核当前用户、项目、文件、精确模型版本、READY 产物和分享权限。
2. 同一精确 READY 产物已有有效分享时复用，不重复创建。
3. 没有有效分享时创建默认 7 天分享。
4. 前端复制成功后只提示“分享链接已复制到剪切板”。
5. 浏览器拒绝剪切板权限时展示可手工复制的只读链接，不谎报复制成功。

## 3. 轻量化回退

前端不选择引擎，只请求“为当前模型准备可分享预览”。后端读取 `preview-options` 和 Provider 健康度选择当前真实可用路线：

- `GLB/GLTF`：`NATIVE_GLTF` 原生 Viewer。
- `OBJ/FBX/STL`：已配置时使用 `BLENDER` 快速预览；产物明确标注低精度，不承诺 BIM 构件语义。
- `RVT/IFC/NWD/NWC`：当前主路线不可用时，允许回退到已配置的 `GLANDAR_LEGACY`。
- `OPEN_IFC`、`REVIT_BRIDGE` 只有实现状态变为真实可用后才进入调度，当前不得生成假 READY。

回退只能选择能够满足目标 Viewer 的 Provider。构件级 BIM 失败时不得静默回退为只有外形的低精度模型并继续标记为正式 BIM 预览。

已有同一源对象版本的可读 READY 产物幂等复用；源对象版本或 checksum 变化时创建新任务，不覆盖旧产物。

## 4. 分享权限

新增 DataHub 项目权限：

- 权限码：`VISUALIZATION_LIGHTWEIGHT_SHARE`
- 名称：`分享轻量化模型`
- 模块：`visualization`
- 数据范围：`PROJECT`

默认角色：

| 角色 | 默认分享权限 |
| --- | --- |
| `SUPER_ADMIN` | 有，覆盖所有有效项目 |
| `PROJECT_OWNER` 项目负责人 | 有 |
| `BIM_LEAD` BIM 负责人 | 有 |
| `DELIVERY_MEMBER` 交付人员 | 无 |
| `PARTICIPANT` 参与者 | 无 |
| `OBSERVER` 观察者 | 无 |

DataHub 管理中心允许把该权限加入自定义角色。项目内同一用户可以通过多个角色合并获得权限，禁止按用户名或前端按钮推断授权。

加入队列继续复用 `VISUALIZATION_LIGHTWEIGHT_REQUEST`；分享还必须同时具备模型查看能力和 `VISUALIZATION_LIGHTWEIGHT_SHARE`。权限、项目成员或账号失效后，该员工创建的有效分享立即停止兑换，项目负责人或超级管理员可以重新创建。

## 5. 分享账本

追加 Flyway 迁移，执行时从最新 main 重新确认版本；当前预期为 `V72`。新增 `visualization_model_shares`，只保存：

- 项目、文件、修订、源对象版本和内容摘要；
- 精确 READY 目标类型与目标 ID；
- 不可枚举的员工侧分享 ID、公开 ID、分享密钥哈希、状态、创建人、创建时间和过期时间；
- 撤销人、撤销时间、最近访问时间和访问计数；
- 创建时的项目授权版本，用于权限变化后 fail-closed。

账本不保存 NAS 路径、bucket、object key、storage URI、引擎 token 或永久签名地址。分享密钥明文只在创建时返回一次。

分享绑定精确不可变模型版本。模型上传新版本后，旧分享不会悄悄切换到新模型；员工必须对新 READY 版本生成新链接。

## 6. 公开访问

分享 URL 采用：

`https://datahub.zhuoyusmart.top/model-share/{publicId}#{secret}`

密钥放在 URL fragment 中，不进入 Nginx、后端访问日志或 Referer。公开页面读取 fragment 后调用一次交换接口，后端校验密钥哈希并签发短时、只读、绑定分享记录与 READY 产物的 Viewer 会话。模型名称、版本和有效期只在交换成功后返回，不能仅凭公开 ID 查询。

公开接口只精确放行：

- 分享元信息和密钥交换；
- 短时 Viewer 会话续期；
- 当前会话绑定的模型资源 Range 读取。

Viewer 会话使用短时签名的 opaque session，不另建长期外部账号；每次资源请求仍回查分享账本，因此撤销后无需等待 session 到期。

每次交换、续期和资源读取都复核：

- 分享仍为 `ACTIVE` 且未过期、未撤销；
- 创建人仍为有效项目成员并具有分享权限，或分享由有效超级管理员创建；
- 项目、文件和修订未停用、归档或回收；
- 精确 READY 产物仍存在且可读；
- 请求只访问当前分享绑定的资源。

失败统一关闭，不回退 NAS，不返回内部 ID、底层对象定位或其他项目信息。公开接口设置访问频率限制、安全响应头和 `no-store`。

## 7. 公开 Viewer

新增无全局导航的公开模型页，复用现有 Viewer 组件但使用公开分享会话：

- 保留旋转、缩放、平移、全屏和 Provider 实际支持的构件拾取。
- 隐藏返回项目、项目切换、文件下载、轻量化重试、技术诊断和内部上下文。
- 页面显示卓羽智能品牌、模型名称、版本和分享有效期。
- 手机端继续支持单指旋转、双指缩放/平移和短按拾取。

不同 Provider 共用同一分享页面外壳，资源票据由后端按 READY 目标类型签发，前端不得拼接 MinIO 或葛兰岱尔地址。

## 8. 审计与失效

记录以下脱敏审计事件：

- 加入轻量化队列、重试；
- 创建、复用、复制和撤销分享；
- 分享兑换成功或拒绝；
- 公开 Viewer 打开和资源访问失败。

审计不记录分享密钥、Viewer session、底层对象位置、构件正文或甲方个人信息。

以下事件立即使链接不可用：主动停止分享、超过 7 天、创建人撤权或停用、项目停用、文件/修订回收、READY 指针失效、对象完整性校验失败。

## 9. 接口契约

员工侧：

- `GET /api/visualization-adapter/projects/{projectId}/files/{fileId}/share-status`
- `POST /api/visualization-adapter/projects/{projectId}/files/{fileId}/lightweight-jobs`
- `POST /api/visualization-adapter/projects/{projectId}/files/{fileId}/model-shares`
- `DELETE /api/visualization-adapter/projects/{projectId}/model-shares/{opaqueShareId}`

公开侧：

- `POST /api/public/model-shares/{publicId}:exchange`
- `POST /api/public/model-share-sessions/{sessionId}:refresh`
- `GET /api/public/model-share-assets/{sessionId}/**`

## 10. 验收

- 项目负责人和 BIM 负责人可以入队、复制链接和停止分享。
- 交付人员、参与者和观察者默认被后端 403 拒绝；授权自定义角色后可分享。
- 撤销分享权限后旧链接立即失效。
- 非模型、NAS_ONLY、无 READY、跨项目、回收、过期、篡改密钥均 fail-closed。
- GLB 原生、Blender 快速预览和葛兰岱尔兼容 READY 各至少验证一个真实样本。
- 公开 Viewer 不需要登录，不能跳到 DataHub 项目页，不能下载源文件。
- 公开资源支持 Range；页面、API 和日志不泄露路径、bucket、object key、token、secret 或 SQL。
- 桌面与 390px 手机浏览器均完成旋转、缩放、全屏和可用时的构件拾取。
- 前后端构建、Flyway fresh/upgrade、权限回归、M3G-8、file-access 和既有登录链路通过。

## 11. 发布边界

本功能先在 `18184 + 隔离数据库 + 一次性对象存储` 验证。当前正式库仍为 `V61`，main 已包含 `V65-V71`；正式发布前必须先完成联合迁移范围和回滚演练，不能单独跳过中间迁移只执行分享迁移。

候选通过不等于正式发布，也不代表 `OPEN_IFC`、`REVIT_BRIDGE` 或 BIM-LW V2 Worker 已正式可用。
