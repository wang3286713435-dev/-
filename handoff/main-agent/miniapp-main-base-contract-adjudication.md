# MINIAPP MAIN-BASE / MAIN-CONTRACT 主线裁决

日期：2026-07-23

状态：`MAIN-BASE DONE / MAIN-CONTRACT DONE / 未发布`

## 一、固定基线

- `MAIN_BASE_SHA`：`bd73249a04d15268a6535058b1dd163b2891ba66`
- `MAIN_CONTRACT_SHA`：`9b9a96fb6973ea869d72bd779e27c5ae3e8ef5b2`
- `MAIN_QUERY_CONTRACT_SHA`：`ae7957700736c2e9076975b82dd896dc6681786b`
- `MAIN_DETAIL_CONTRACT_SHA`：`df19fa5ec755bffb4a22d49e005269b0f86de1c8`
- 正式 `8080` 产品提交仍为：`848b5247230787c153194d074490465fec9a5792`
- main 仓库迁移文件：V1-V58
- 正式数据库：V58
- 本批未切换正式 `8080`，未推进正式数据库或 MinIO，未发布公网。

小程序基础能力先同步 `9b9a96fb`；进入 APP-DIRECTORY 前再同步
`ae795770` 和 `df19fa5e`。顺序固定为
`9b9a96fb -> ae795770 -> df19fa5e`，禁止整体合并小程序历史。

## 二、稳定资源身份

所有客户端 wire ID 均为不透明字符串，不把数据库自增主键、NAS 路径或对象 key
作为公开身份：

- `directoryId`
- `parentId`
- `fileId`
- `revisionId`
- `trashEntryId`
- `copyTaskId`
- `zipTaskId`
- `uploadSessionId`

`parentId` 和当前资源不适用的其他 ID 可以为 `null`。旧 `directoryRef` 仅保留
兼容读取，不能继续作为新写操作身份。

## 三、统一动作与权限码

唯一动作集合：

`VIEW / PREVIEW / DOWNLOAD / CREATE_DIR / UPLOAD / UPLOAD_VERSION / COPY / MOVE / RENAME / SWITCH_CURRENT / TRASH / RESTORE / ZIP`

后端权限码固定为 `FILE:<ACTION>`，例如 `FILE:VIEW`、`FILE:CREATE_DIR`。

旧客户端动作必须做单向映射，不再冻结第二套名字：

| 旧名字 | 统一动作 |
|---|---|
| `LIST` | `VIEW` |
| `CREATE_DIRECTORY` | `CREATE_DIR` |
| `SWITCH_VERSION` | `SWITCH_CURRENT` |
| `CREATE_ZIP` | `ZIP` |

动作集合已经冻结；内部员工、外部成员和观察者的实际动作投影由
`MAIN-PERMISSION` 依据当前项目成员关系、共享范围和撤权状态计算，不能由前端自行授予。

## 四、统一错误码

- `FILE_RESOURCE_NOT_FOUND`
- `FILE_ACCESS_CONTEXT_INVALID`
- `FILE_ACTION_FORBIDDEN`
- `FILE_DIRECTORY_BINDING_MISSING`
- `FILE_TARGET_NAME_CONFLICT`
- `FILE_DIRECTORY_CYCLE`
- `FILE_REVISION_CONFLICT`
- `FILE_TASK_QUOTA_EXCEEDED`
- `FILE_SCAN_REJECTED`
- `FILE_RESOURCE_TRASHED`
- `FILE_REVISION_NOT_SWITCHABLE`

跨项目和不可见资源统一返回 `FILE_RESOURCE_NOT_FOUND`，避免泄露资源是否存在。
错误响应不得包含数据库、NAS、bucket、object key、storage URI、token、secret 或 SQL。

## 五、共享 owner

| 范围 | 唯一 owner | 位置 |
|---|---|---|
| Java DTO、动作、错误码 | main contract owner | `backend/delivery-shared/**/contract/file/**` |
| OpenAPI schema | main app owner | `backend/delivery-app/**/UnifiedFileContractOpenApiConfiguration*` |
| TypeScript 生成契约 | main contract owner | `packages/platform-contracts/**` |
| 目录、文件、revision、回收、复制、ZIP、Outbox | DataHub storage owner | `backend/delivery-data-steward/**` |
| 角色动作和项目数据范围 | main permission owner | `backend/delivery-core/**` |
| Collab 适配 | Collab owner | `backend/delivery-collaboration/**` |
| BIM READY 与 Viewer | visualization owner | `backend/delivery-visualization-adapter/**` |
| 正式 Flyway、统一 JAR、发布 | main owner | `backend/delivery-app/**` |

小程序模块只消费 Gateway/DTO，不得直写共享表、对象存储或迁移。

## 六、迁移编号冻结

本批契约不新增迁移。

| 版本 | owner | 用途 |
|---|---|---|
| V59 | miniapp DB-0 | minimum-launch hardening，已全局保留但未正式发布 |
| V60 | M3Y-5A2 | 稳定资产身份、动态 NAS 来源、对象修复状态 |
| V61 | M3Y-5B | multipart session、part、checksum、过期清理 |
| V62 | M3Y-5C | canonical 逻辑目录和历史回填 |
| V63 | M3Y-6 | 引用注册表、保留策略和联合恢复 |
| V64 | FM shared ledger | revision、trash、outbox、权限兼容和 copy origin |

实现分支不得自行猜测或复用上述编号。

## 七、Worker 共享文件占用

正式对象化 Worker 继续运行。以下文件仍由 M3Y owner 独占，小程序和 FM 并行分支
不得修改：

- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageMigrationApplicationService.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageObjectificationAutopilotScheduler.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageObjectificationRuntimePolicy.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/dto/AssetDtos.java`
- `frontend/src/modules/data-steward/api/dataSteward.ts`
- `frontend/src/modules/data-steward/pages/DataStewardFileServicePage.vue`
- `scripts/dev/check-m3y3-queue-continuation-failure-pool.sh`
- `scripts/dev/check-m3y4-auto-enqueue-coverage-closure.sh`

## 八、验证

- `delivery-shared` 契约测试：4 项通过。
- `delivery-app` OpenAPI 契约测试：1 项通过。
- TypeScript 契约测试：3 项通过。
- TypeScript typecheck：通过。
- 正式健康检查：`UP`。
- launchd Worker PID 保持 `7320`，未被本批重启。

`MAIN-CONTRACT` 只冻结接口语言，不表示目录、上传、复制、ZIP、回收或权限实现已经完成。

## 九、只读目录与搜索契约

`ae795770` 追加冻结：

- `FileSearchScope`：`CURRENT_DIRECTORY / DESCENDANTS / PROJECT`
- `FileDirectoryIdentityMode`：`CANONICAL / LEGACY_HYBRID`
- `UnifiedFileBreadcrumb`
- `UnifiedFileBrowserEntry`
- `UnifiedFileBrowserPage`

FM-1 和小程序 APP-DIRECTORY 使用同一只读命名空间：

- `GET /api/collaboration/projects/{projectId}/files-v2/root`
- `GET /api/collaboration/projects/{projectId}/files-v2/directories/{directoryId}/entries`
- `GET /api/collaboration/projects/{projectId}/files-v2/search`
- `GET /api/collaboration/projects/{projectId}/files-v2/files/{fileId}`

分页只采用不透明游标：

- 初次请求不传 `cursor`。
- `limit` 默认 `50`，最小 `1`，最大 `100`。
- 下一页只回传响应中的 `nextCursor`，不得自行解析或修改。
- 目录条目固定排在文件前，再按服务端规范名和稳定身份升序。
- cursor 与项目、工作区权限版本、目录、搜索范围、关键词和排序绑定；
  失效或跨项目使用统一返回 `FILE_ACCESS_CONTEXT_INVALID`。

查询参数：

- 目录 entries：`cursor`、`limit`，以及可选 `resourceType=DIRECTORY|FILE`。
- 搜索：`query`、`scope`、可选 `directoryId`、`cursor`、`limit`。
- `CURRENT_DIRECTORY` 与 `DESCENDANTS` 必须提供当前 `directoryId`；
  `PROJECT` 由服务端锁定当前工作区项目，不接受另一个项目 ID。

`LEGACY_HYBRID` 不使用路径或数据库行号作为 wire identity：

- 目录使用 main adapter 生成的项目绑定 `ldh_*` 不可逆句柄。
- 尚无 asset UUID 的文件使用项目绑定 `lfh_*` 不可逆句柄。
- 句柄由服务端校验并解析，只允许只读；不能保存为 canonical ID，也不能进入写接口。
- 响应必须标记 `identityMode=LEGACY_HYBRID`；M3Y-5C 完成后重新查询获得
  canonical identity。

文件详情端点固定返回 `UnifiedFileDetail`，只包含：

- 当前项目锁定的 `UnifiedFileResourceAccess`；
- 文件名、扩展名、MIME、业务文件类型和大小；
- 当前 revision 序号、版本标签；
- 专业、业务分类、创建/更新时间及人员显示名；
- 脱敏位置标签、预览状态和模型状态。

详情 DTO 不包含 `storageUri`、bucket、object key、NAS 路径、checksum、数据库行、
token、secret 或 SQL。`locationLabel` 只用于员工识别业务位置，不是可解析的真实路径。

当前提交只冻结共享 DTO、端点路径和 OpenAPI schema。真实 endpoint 与句柄解析仍需 main-owned
`MAIN-QUERY-1` 独立实现和隔离验收；在其合入前，FM-1/APP-DIRECTORY 可以完成 UI
与 adapter 接线，但不得把契约 mock 表述为真实目录已经可用。

## 十、允许同步的文件

基础契约 `9b9a96fb`：

- `backend/delivery-shared/src/main/java/com/zhuoyu/delivery/shared/contract/file/FileAction.java`
- `backend/delivery-shared/src/main/java/com/zhuoyu/delivery/shared/contract/file/UnifiedFileDtos.java`
- `backend/delivery-shared/src/main/java/com/zhuoyu/delivery/shared/contract/file/UnifiedFileErrorCode.java`
- `backend/delivery-app/src/main/java/com/zhuoyu/delivery/UnifiedFileContractOpenApiConfiguration.java`
- `packages/platform-contracts/**`

查询契约 `ae795770`：

- `FileSearchScope.java`
- `FileDirectoryIdentityMode.java`
- 上述 `UnifiedFileDtos`、OpenAPI configuration、`packages/platform-contracts/**` 的增量
- 对应 Java/OpenAPI/TypeScript tests

详情契约 `df19fa5e`：

- `UnifiedFileDtos.FileDetail`
- `UnifiedFileDetail` OpenAPI schema
- `UnifiedFileDetail` TypeScript 生成契约
- 对应 Java/OpenAPI/TypeScript tests

三个提交均不含 Flyway、controller、repository、Worker、正式配置或发布文件。
