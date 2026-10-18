# FM-0：统一文件管理器主线裁决

日期：2026-07-23

状态：`已裁决；FM-1 只读候选及真实查询接线已合入 main，默认关闭且尚未发布；写能力继续等待 M3Y 依赖`

确认规格：

- `docs/superpowers/specs/2026-07-23-collaboration-unified-file-manager-design.md`
- 规格来源提交 `093d42e6` 已以单提交方式纳入 main；未合并旧协同分支历史。

## 一、主线基线

FM-0 裁决时的产品基线：

- M3Y-4R 正式 Worker 产品提交：`848b5247`
- FM 规格纳入：`82009cb5`
- DataHub 安全进入 Collab：`a2cf00f5`
- Collab 返回 DataHub：`17311923`
- FM 开发基线：`17311923`

`c1f1cf12` 不再摘取：main 的 `check-int-be1-unified-backend.sh` 已包含更完整的合法 PID 校验，并保留动态候选 `BASE_URL` 行为。

上述两个产品窄提交只建立父子平台入口和返回路径，不代表统一文件管理器已经完成或发布。

## 二、M3Y 接入检查点

| 数据底座检查点 | 允许 FM 做什么 | 仍然禁止 |
|---|---|---|
| M3Y-4R 一小时观察通过 | FM-0；FM-1 只读 Collab 前端候选 | 文件写入、第二套上传、物理清理、正式发布 |
| M3Y-5A2 验收通过 | 共享查询绑定稳定 asset UUID；识别 `OBJECT_REPAIR_REQUIRED` | 仍不得自建 multipart 或 canonical 目录 |
| M3Y-5B 验收通过 | FM 上传、普通文件版本和断点续传接入同一实现 | 第二套 multipart、绕过扫描直接可见 |
| M3Y-5C 验收通过 | canonical 目录树、分页、搜索、移动、复制、重命名、回收站 | NAS 路径身份、直接物理 NAS 操作 |
| M3Y-6 验收通过 | 生命周期和物理 GC 可进入隔离验收 | 门禁前生成墓碑、解除对象引用或删除 MinIO 字节 |

FM 不得通过提前实现同类能力来绕过这些检查点。

## 三、共享模块与 owner

| 能力 | 唯一模块 | 唯一 owner | 约束 |
|---|---|---|---|
| `FileLedgerCommandFacade`、事务和持久化 | `backend/delivery-data-steward` | DataHub 存储 owner | 两端所有新写入口最终进入该门面 |
| provider-neutral DTO、动作码和错误码 | `backend/delivery-shared/.../contract/file` | main contract owner | DataHub、Collab、小程序只同步窄契约提交 |
| Collab 会话、成员和资源归属适配 | `backend/delivery-collaboration` | Collab owner | 不建立第二套目录、文件、版本或对象表 |
| 项目文件 Outbox | `backend/delivery-data-steward` | DataHub 存储 owner | 与业务事务同提交，至少一次投递 |
| 引用注册表、保留策略和 GC | `backend/delivery-data-steward` | main lifecycle owner | M3Y-6 前物理删除开关固定关闭 |
| `StorageService`、票据失效、Flyway | main 共享热点 | main owner | 其他分支不得并发修改或自行分配迁移号 |
| 协同文件管理 UI | `collaboration-frontend` | Collab frontend owner | 通过协同 API 适配，不直接调用 `/api/data-steward/**` |

## 四、Flyway 冻结

当前主线已执行到 V58；V59 已由小程序最小上线加固使用并全局保留，不得复用。

主 agent 冻结后续编号：

| 版本 | owner | 用途 |
|---|---|---|
| V60 | M3Y-5A2 | 稳定资产身份、动态 NAS 来源和对象修复状态 |
| V61 | M3Y-5B | multipart session、part、checksum 和过期清理 |
| V62 | M3Y-5C | canonical 逻辑目录和历史回填 |
| V63 | M3Y-6 | 引用注册表、保留策略和恢复基础 |
| V64 | FM shared ledger | revision/trash/outbox/权限兼容，以及复制来源字段 |

V64 只能追加 `originType / originOperationId` 等复制来源字段，不得修改已经执行的 V56，也不得使用虚假 `source_upload_session_id` 表示复制。

后续 FM 新迁移由主 agent 逐批分配，不允许实现分支自行猜号。

## 五、统一状态口径

### 对象状态

- `OBJECT_STORED`：active object version 和真实对象均可读，允许按权限操作。
- `NAS_ONLY`：台账可见、淡灰展示；打开、预览、下载、转换和写操作全部拒绝。
- `OBJECT_REPAIR_REQUIRED`：数据库称已对象化但对象本体不可读；进入修复池，不回退 NAS。
- 后台对象化可以读取通过稳定性门禁的 NAS 源文件，但用户链路不能直接读取 NAS。

### 旧生命周期状态

| 旧状态/组合 | FM 可见性 | 票据 | 处理 |
|---|---|---|---|
| `PROCESSED` 且 revision/object 有效 | 正常显示 | 可按权限签发 | 回填 canonical 状态 |
| `QUARANTINED` 且有已验证回收记录 | 仅回收站 | 立即失效 | 映射回收状态 |
| `TOMBSTONE` 且有已验证回收记录 | 仅审计/回收治理 | 禁止 | M3Y-6 前保持 hold |
| 待删除审批 | 普通列表隐藏 | 禁止 | 迁入统一回收草案 |
| 状态矛盾、裸 soft-delete、缺引用证据 | 不作为正常文件 | 禁止 | `LEGACY_HOLD` 人工治理 |

回收目录时，自身和任一祖先回收都会使子孙资源及旧票据立即失效。恢复只建立新 epoch，旧票据不能复活。

## 六、权限迁移

V64 的后端动作码冻结为：

`VIEW / PREVIEW / DOWNLOAD / CREATE_DIR / UPLOAD / UPLOAD_VERSION / COPY / MOVE / RENAME / SWITCH_CURRENT / TRASH / RESTORE / ZIP`

- 有效、在职的内部项目成员具备当前项目已对象化文件的上述动作。
- 外部成员在建立资产分享账本前没有文件权限。
- 观察者只对明确分配范围拥有 `VIEW / PREVIEW / DOWNLOAD`。
- 停用账号、非项目成员和跨项目资源全部拒绝。
- 每次请求由服务端复核实时成员、动作码、资源 projectId 和生命周期状态；前端按钮不是安全边界。
- 模型发布、READY 切换、工程节点调整和经营权限继续走既有专用权限，不随文件动作整体放大。

## 七、FM-1 并行边界

M3Y-4R 稳定性门禁已通过，因此允许从 `17311923` 创建 FM-1 只读候选。

允许修改：

- `collaboration-frontend/**`
- FM 自有只读 API adapter、组件和测试
- `docs/superpowers/**` 与 `handoff/main-agent/**` 中 FM 文档

明确禁改：

- `backend/**`
- 所有 Flyway 文件
- DataHub `frontend/**`
- `StorageService`
- `StorageMigrationApplicationService`
- 对象化 queue、worker、autopilot 和巡检
- staged upload、revision、文件命令热点
- 正式配置、launchd、Nginx 和公网静态站点

FM-1 只允许分页/目录/搜索交互候选和 `LEGACY_HYBRID` 内部只读适配，不允许写命令，不允许发布，也不得宣称完整文件管理器可用。

## 八、任务图

- [x] `FM-0`：规格、main 基线、owner、迁移号、状态和权限裁决。
- [x] `FM-1`：Collab 只读交互候选及真实查询接线已合入 main；依赖
  M3Y-4R，默认功能开关关闭且尚未发布。
- [ ] `FM-2`：canonical 目录树、分页、搜索；依赖 M3Y-5C。
- [ ] `FM-3`：multipart、普通 revision 和模型版本适配；依赖 M3Y-5B。
- [ ] `FM-4`：逻辑新建、复制、移动、重命名、回收、恢复和即时失效；依赖 FM-2 + FM-3。
- [ ] `FM-5`：ZIP、Outbox、跨端同步、权限、性能和终端 QA；依赖 FM-2 + FM-3 + FM-4。
- [ ] `FM-6`：引用注册表、30 天 GC、恢复演练和正式发布；依赖 M3Y-6 + FM-5。

FM-6 前只允许 `ELIGIBLE / PURGE_BLOCKED`，禁止墓碑、解除引用和删除 MinIO 字节。

## 九、FM-1 至 FM-6 执行矩阵

所有 FM 分支先同步共享基础契约
`9b9a96fb6973ea869d72bd779e27c5ae3e8ef5b2`；FM-1 再同步只读查询契约
`ae7957700736c2e9076975b82dd896dc6681786b` 和安全详情契约
`df19fa5ec755bffb4a22d49e005269b0f86de1c8`。固定顺序为
`9b9a96fb -> ae795770 -> df19fa5e`。不得重复定义动作、资源 ID、分页 DTO、
文件详情、错误码或 OpenAPI schema。

| 批次 | owner | 准确依赖 | 允许修改 | 明确禁改 | 验收与合并门禁 |
|---|---|---|---|---|---|
| FM-1 | Collab frontend owner | `bd73249a` FM-0 边界 + `9b9a96fb` MAIN-CONTRACT + `ae795770` MAIN-QUERY-CONTRACT + `df19fa5e` MAIN-DETAIL-CONTRACT + M3Y-4R | `collaboration-frontend/src/**`、自有测试和报告 | `backend/**`、Flyway、DataHub `frontend/**`、Storage、上传、revision、Worker | 可在独立干净工作树并行；前端构建和桌面/390px 只读验收通过后可合并；真实数据联调等待 main-owned MAIN-QUERY-1；不得发布或宣称完整文件管理器 |
| FM-2 | DataHub query owner + Collab adapter owner | M3Y-5A2 + M3Y-5C + MAIN-CONTRACT | `delivery-data-steward` canonical 查询、`delivery-collaboration` 只读适配、两端查询 UI | 自建目录表、NAS 路径身份、第二套文件台账、Worker 热点 | 仅在 `18184 + 隔离 schema + 一次性 MinIO` 验证；V62 由 M3Y-5C owner 领取，FM 不另建迁移 |
| FM-3 | DataHub upload/revision owner + Collab adapter owner | M3Y-5B + MAIN-CONTRACT | 共享 staged upload、multipart、普通 revision 的窄适配及两端 UI | 第二套 multipart、覆盖不可变 revision、绕过扫描直接可见 | 复用 V61，不得自行追加同义迁移；断点续传、幂等和隔离扫描通过后可合并，仍不可发布 |
| FM-4 | DataHub file-ledger owner | FM-2 + FM-3 + M3Y-5C | `FileLedgerCommandFacade`、复制/移动/重命名/回收/恢复、票据 epoch 失效、Collab adapter | 跨项目命令、直接改 MinIO 对象 key、提前物理删除 | V64 只有在 V60-V63 已落 main 且 main owner 明确开批后可领取；命令、回滚和跨项目拒绝均在隔离环境验证 |
| FM-5 | Main integration owner + frontend owners | FM-2 + FM-3 + FM-4 | ZIP task、Outbox、跨端同步、性能分页/虚拟列表、桌面/手机 QA | 第二套 ZIP 存储、无审计分享、绕过权限的临时链接 | 18184 隔离联调和 DataHub/Collab/移动端联合验收通过后可合并；若需迁移须重新向 main 申请，不能占用 V60-V64 |
| FM-6 | Main lifecycle/release owner | M3Y-6 + FM-5 | 引用注册表、30 天保留、GC、联合恢复、发布与回滚脚本 | 无引用证据删对象、提前墓碑、自动正式发布 | 先在隔离库/MinIO 完成恢复演练和零引用删除证明；只有 FM-6 可申请正式员工发布 |

### 迁移领取条件

- V60-V63 分别由 M3Y-5A2、5B、5C、6 独占；FM 分支只能消费其结果。
- V64 由 main owner 在 FM-4 开始前分配；在 V60-V63 未合入并验收前不得创建。
- FM-1 是纯前端批次，不得新增迁移。
- 任何批次需要 V64 之后的新迁移，都必须回到 main 重新申请，禁止预占。

### 隔离资源

- 共享后端候选统一使用 `18184`，不得占用或切换正式 `8080`。
- 数据写验收必须使用一次性隔离 schema、受限数据库账号和一次性 MinIO。
- FM-1 纯前端阶段可连接 18184 的只读候选；没有候选时只能使用契约 mock，
 不能以 mock 结果替代真实联调验收。
- 所有批次合并后仍默认不发布；正式静态站点、正式 JAR 和正式数据库只由
  FM-6 发布门禁统一裁决。

## 十、正式发布门禁

只有 FM-2 至 FM-6 全部在 `18184 + 隔离 schema + 一次性 MinIO` 通过，并完成统一 JAR、跨项目权限、真实预览、恢复和回滚验收后，才能对员工宣称完整文件管理器上线。

当前允许表述：

> 统一文件管理器规格和主线架构已经冻结，FM-1 只读候选及真实查询接线
> 已合入 main，但默认关闭且尚未发布；完整写入、版本、回收和清理能力仍受
> M3Y 依赖门禁约束。

## 十一、FM-1 真实接口裁决

FM-1 的只读 URL 与响应模型已经冻结：

- `GET /api/collaboration/projects/{projectId}/files-v2/root`
- `GET /api/collaboration/projects/{projectId}/files-v2/directories/{directoryId}/entries`
- `GET /api/collaboration/projects/{projectId}/files-v2/search`
- `GET /api/collaboration/projects/{projectId}/files-v2/files/{fileId}`

目录与搜索使用服务端不透明 cursor 分页，默认 `50`、最大 `100`；详情使用
`UnifiedFileDetail`，不返回底层存储定位或真实路径。

`MAIN-QUERY-1` 已由 main-owned 提交
`2599843617b157bf7092baa46b3d455fd308eeab` 实现并通过隔离验收：

- 候选端口：`18184`
- 隔离数据库与受限账号：专项脚本创建并在结束时清理
- 专项脚本：`scripts/dev/check-main-query1-unified-file-read.sh`
- 结果：`PASS=23 FAIL=0`
- 正式 `8080` 的 PID、JAR、SHA-256 和正式 Flyway 前后未变化

实现已包含：

- 工作区锁定和实时项目成员、`FILE:VIEW:PROJECT` 权限复核
- 每页、每条资源和详情的 projectId 归属复核
- `LEGACY_HYBRID` 的 `ldh_ / lfh_ / lrh_` 句柄
- `CANONICAL` 的 `cdh_ / cfh_ / crh_` 句柄
- 服务端 opaque cursor、按层目录、项目搜索和详情查询
- DataHub 同一目录、文件、revision、object version、预览和模型台账适配

因此当前裁决更新为：**MAIN-QUERY-1 已完成，FM-1 已接入真实只读 API 并
以窄提交合入 main；默认功能开关保持关闭，尚不允许发布。**

## 十二、FM-1 候选接线裁决

原候选提交：

- UI 候选：`4a20b492e7e598c09d64d7bc4b78d2f93c2db7f4`
- 交接文档：`b21430036334c5a2f28bf1caa92819248c50ec26`
- 分支：`codex/fm1-readonly-file-manager`

候选的桌面/移动布局、懒加载目录树、响应校验和只读动作过滤可以保留，但接线时
必须消除以下契约差异：

1. 主线以 `nextCursor / hasMore / total` 分页。候选当前的任意数字页跳转不能映射成
   客户端 `slice`；应改成 cursor 历史驱动的上一页/下一页，或由后端以后续契约新增
   可验证的页码语义。
2. 候选的 `CURRENT` 必须在 adapter 内显式映射为
   `CURRENT_DIRECTORY`；`DESCENDANTS / PROJECT` 保持同名。
3. 项目根目录不是 `null` 身份。首次请求使用 `/root`，响应中的 opaque
   `directoryId` 是根目录唯一身份；面包屑和后续 entries 均使用该句柄。
4. 目录树每一层必须持续读取 cursor 直到该层 `hasMore=false`，不能只拿第一页冒充
   完整层级，也不能一次请求整个项目目录树。
5. `BrowserEntry` 不提供候选自定义的 `fileCount / totalSizeBytes` 聚合字段。FM-1
   不得伪造；本批隐藏这些数字，后续如确有价值由共享查询契约单独增加。
6. 文件详情必须点击后调用 `/files/{fileId}`，不能把列表摘要当作完整详情。
7. 所有请求携带 `X-Collaboration-Session`；401/403/404 必须清理或关闭当前资源状态，
   不得使用旧缓存继续显示跨项目内容。

接线允许修改：

- `collaboration-frontend/src/api/**`
- `collaboration-frontend/src/components/files/**`
- `collaboration-frontend/src/types/file-manager.ts`
- 对应只读测试、视图接入和 FM 交接报告

接线仍禁止修改：

- `backend/**`
- Flyway
- DataHub `frontend/**`
- Storage、上传、revision、Worker、Autopilot
- 正式 `8080`、正式数据库、正式 MinIO 和公网静态站点

接线门禁：

- 从包含 `25998436` 的最新干净 main 重新建立/更新候选，不能整体合并旧协同历史。
- `collaboration-frontend` 全量测试、typecheck、production build 通过。
- 在 `18184 + 隔离 schema` 使用真实项目完成根目录、按层目录、cursor、搜索、详情、
  NAS_ONLY 灰显和 503/504 防串项目验证。
- 接线已由 main 提交 `843b6082` 完成；UI 候选在 main 中对应
  `4205e3a6`，真实查询后端为 `25998436`。
- `collaboration-frontend` 测试 `261/261`、typecheck、默认/候选生产构建和
  `MAIN-QUERY-1` 隔离联调 `PASS=23 FAIL=0` 均通过。
- FM-1 已作为只读基础合入 main，但 `VITE_COLLAB_UNIFIED_FILE_MANAGER`
  默认关闭；完整文件管理器仍必须等待 FM-2 至 FM-6。
