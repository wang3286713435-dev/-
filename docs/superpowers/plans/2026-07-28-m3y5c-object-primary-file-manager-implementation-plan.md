# M3Y-5C 对象主存文件管理收口实施计划

## 1. 执行基线

- 设计规格：`docs/superpowers/specs/2026-07-28-m3y5c-object-primary-file-manager-design.md`
- 设计提交：`149e5a36`
- 计划编写时 main：`149e5a36`
- 当前最高 Flyway：`V70`
- 本批新增迁移：`V71__m3y5c_object_primary_file_manager.sql`
- 正式 `8080`、正式数据库、正式 MinIO 和对象化 Worker 不作为开发测试资源。
- 现有 `handoff/test-agent/current-prompt.md` 与 `handoff/test-agent/latest-report.md` 修改由并行任务持有，本批不得修改、暂存或提交。

## 2. 提交拆分

本批按以下顺序形成六个可独立审查且保持绿色的小提交：

1. `feat(storage): add m3y5c schema and capability contract`
2. `feat(storage): promote legacy projects by file capability`
3. `feat(storage): allow controlled nas-only downloads`
4. `feat(storage): complete logical file commands`
5. `feat(frontend): enable object-primary file management`
6. `test(storage): verify m3y5c isolated file manager`

每完成一个提交立即运行该提交对应的聚焦测试和 `git diff --check`。禁止 `git add -A`。

## 3. Task 1：先建立失败测试与迁移门禁

### 文件

- 新增：`backend/delivery-app/src/test/java/com/zhuoyu/delivery/app/M3y5cMigrationSafetyTest.java`
- 新增：`backend/delivery-app/src/test/java/com/zhuoyu/delivery/app/M3y5cMigrationMysqlIntegrationTest.java`
- 新增：`backend/delivery-data-steward/src/test/java/com/zhuoyu/delivery/datasteward/nas/application/FileCapabilityPolicyTest.java`
- 新增：`backend/delivery-data-steward/src/test/java/com/zhuoyu/delivery/datasteward/storage/NasOnlyDownloadPolicyTest.java`
- 新增：`backend/delivery-data-steward/src/test/java/com/zhuoyu/delivery/datasteward/nas/application/ObjectPrimaryCutoverServiceTest.java`

### 红灯断言

1. V71 只能追加，不允许修改 V1-V70 checksum。
2. 文件访问票据可表达 `LEGACY_NAS_PINNED`，且必须绑定 file、project、source binding、binding row version、size、mtime 和过期时间。
3. `OBJECT_STORED` 文件能力不依赖同项目 `NAS_ONLY` 数量。
4. `NAS_ONLY` 只允许 `DOWNLOAD`；`PREVIEW`、`RENAME`、`MOVE`、`COPY`、`TRASH` 全部拒绝。
5. `OBJECT_REPAIR_REQUIRED` 不允许预览和下载。
6. 历史项目存在残余 `NAS_ONLY` 时仍可通过对象主存提升预览。
7. 来源歧义、来源不可读、row version 漂移和传输中变化全部 fail-closed。
8. 跨项目、账号停用、撤权、文件回收和祖先目录回收使票据失效。
9. 复制后目标文件拥有独立 fileId、assetUuid 和 revision 链，但初始对象字节可复用。

### 验证

```bash
cd backend
./mvnw -pl delivery-app,delivery-data-steward -am test \
  -Dtest=M3y5cMigrationSafetyTest,M3y5cMigrationMysqlIntegrationTest,FileCapabilityPolicyTest,NasOnlyDownloadPolicyTest,ObjectPrimaryCutoverServiceTest \
  -Dsurefire.failIfNoSpecifiedTests=false
```

执行时先在本地确认新增断言会失败，再补实现使测试转绿；失败状态不单独提交到 main。

## 4. Task 2：V71 数据约束

### 文件

- 新增：`backend/delivery-app/src/main/resources/db/migration/V71__m3y5c_object_primary_file_manager.sql`
- 修改：Task 1 中的迁移测试

### V71 变更

1. `data_file_resources`
   - 增加 `row_version BIGINT NOT NULL DEFAULT 0`，用于逻辑命令并发控制。
2. `data_project_storage_workspaces`
   - 增加 `cutover_generation BIGINT NOT NULL DEFAULT 0`。
   - 增加 `legacy_readonly_enabled TINYINT NOT NULL DEFAULT 1`。
   - 增加 `cutover_at TIMESTAMP NULL`。
   - 增加 `row_version BIGINT NOT NULL DEFAULT 0`。
3. `data_file_access_tickets`
   - 增加 `source_binding_id`、`source_binding_row_version`、`source_snapshot_size_bytes`、`source_snapshot_mtime_millis`。
   - 增加到 `data_file_source_bindings` 的外键和查询索引。
   - 将 read policy 精确扩展为 `LEGACY_NAS_PINNED`。
   - CHECK 约束保证对象票据只能绑定 object version，NAS 票据只能绑定 source binding，二者不能混用。
4. 新建 `data_file_copy_origins`
   - 保存 project、source file/revision/object version、target file/revision 和创建人。
   - 所有外键包含 project/file scope，禁止跨项目来源绑定。
   - target file 每个首版本最多一条 copy origin。

V71 不回填业务数据、不提升项目、不创建票据、不复制对象，只提供约束。

### 验证

- MySQL 8.4 fresh V1→V71。
- 隔离克隆从 V70→V71。
- 约束负例：对象/NAS 票据混绑、跨项目 copy origin、重复 target origin、NULL snapshot 均失败。
- 两次 clean build 的迁移 checksum 一致。

## 5. Task 3：历史项目按文件能力提升

### 文件

- 新增：`backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/nas/application/ObjectPrimaryCutoverService.java`
- 新增：`backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/nas/application/FileCapabilityPolicy.java`
- 修改：`backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/nas/repository/LogicalDirectoryRepository.java`
- 修改：`backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/nas/repository/ControlledNasRepository.java`
- 修改：`backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/nas/controller/ControlledNasController.java`
- 修改：`backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/nas/dto/ControlledNasDtos.java`
- 修改：`backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/dto/AssetDtos.java`
- 修改：`backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/application/CatalogApplicationService.java`

### 路由

- `GET /api/data-steward/projects/{projectId}/nas/object-primary-cutover`
  - 超级管理员只读预览。
  - 返回对象文件、NAS_ONLY、修复项、目录冲突、无目录文件和提升资格。
- `POST /api/data-steward/projects/{projectId}/nas/object-primary-cutover`
  - 仅超级管理员。
  - 要求 `confirmed=true` 与预览返回的 `cutoverGeneration`。
  - generation 漂移时拒绝。

### 提升事务

1. 锁定项目 workspace。
2. 重算预览并复核 generation。
3. 检查 MinIO marker、HEAD 和最小 Range。
4. 检查所有 `OBJECT_STORED` active object version 可读；异常文件转为修复项并阻断该项目提升。
5. 按现有 `logical_path` 幂等建立目录祖先链。
6. 为文件回填 `logical_directory_id`。
7. 将 active 目录切换为 `LOGICAL_OBJECT`。
8. 将 workspace 更新为 `OBJECT_PRIMARY / READY`，保留 `legacy_readonly_enabled=1`。
9. 写脱敏审计；不修改 NAS 和 MinIO 对象。

### 文件能力

目录/文件列表一次返回 `allowedActions` 和简短 `disabledReason`。能力必须由后端结合统一 `FILE:*` 权限、文件状态、生命周期和当前对象可读性裁定。

`OBJECT_STORED` 的改名、移动和回收不再检查项目内是否仍有 NAS_ONLY，只要求当前文件对象有效且目标目录为 `LOGICAL_OBJECT`。

## 6. Task 4：NAS_ONLY 受控下载

### 文件

- 新增：`backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/NasOnlyDownloadService.java`
- 修改：`backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/application/DynamicNasSourceBindingService.java`
- 修改：`backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/application/AssetApplicationService.java`
- 修改：`backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/repository/FileAccessTicketRepository.java`
- 修改：`backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/controller/AssetController.java`
- 修改：`backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageService.java`

### 行为

1. `PREVIEW` 仍只接受可读对象版本。
2. `DOWNLOAD` 对对象文件继续签发 `OBJECT_VERSION_PINNED`。
3. `DOWNLOAD` 对 `NAS_ONLY`：
   - 要求唯一 active source binding；
   - 解析路径必须落在项目受控映射根内；
   - 签发时冻结 binding id、row version、size 和 mtime；
   - 读取时重新检查账号、项目权限、文件生命周期、binding、路径边界、size 和 mtime；
   - 支持 Range；读取期间发生变化则中止；
   - 票据过期、重放、撤权、回收或来源变化均拒绝。
4. 不返回 NAS 路径、mapping root、bucket、object key 或 storage URI。
5. 来源不可读或歧义时复用数据质量治理台账创建/更新治理项，并通知项目管理员。

## 7. Task 5：完整逻辑文件命令

### 文件

- 修改：`backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/nas/application/ControlledNasApplicationService.java`
- 修改：`backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/nas/repository/ControlledNasRepository.java`
- 修改：`backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/nas/repository/LogicalDirectoryRepository.java`
- 修改：`backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/nas/controller/ControlledNasController.java`
- 修改：`backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/nas/dto/ControlledNasDtos.java`

### 能力

- 保留并加强新建目录、上传、改名、移动、回收和恢复。
- 新增：
  - `POST /files/{fileId}:copy`
  - `POST /directories:copy`
- 剪切继续复用 move，不建立独立持久化概念。
- 每个命令要求 `confirmed=true`、幂等键和 expected row version。
- 更新语句必须包含 project、file/directory、row version 和 lifecycle 条件。
- 目录复制先建立完整目标结构，再批量创建独立文件记录、revision 和 object version 引用；任一失败整体回滚。
- 禁止跨项目复制、移动和恢复。
- 回收文件或目录后，立即使关联 active ticket 失效。
- 不物理删除对象和 NAS 文件。

### 已有能力修正

- 将旧 `quarantine` 用户文案统一为“回收站”，保留后端兼容路由。
- 回收保留期不触发物理清理；NAS 至少两个月只读备份门禁不在本批自动执行。
- 上传同名但内容不同的文件按统一版本链策略处理，不静默覆盖。

## 8. Task 6：DataHub 文件管理器接线

### 文件

- 修改：`frontend/src/modules/data-steward/api/dataSteward.ts`
- 修改：`frontend/src/modules/data-steward/components/AssetProjectFileBrowser.vue`
- 修改：`frontend/src/modules/data-steward/components/AssetProjectFileBrowser.test.mjs`
- 必要时新增同目录下聚焦组件，避免继续扩大单一 Vue 文件。

### 交互

1. 删除 `objectPrimaryReady` 对对象文件的项目级总阻断，完全使用后端 `allowedActions`。
2. `OBJECT_STORED` 正常展示，开放权限允许的预览、下载、改名、移动、复制、剪切、回收和恢复。
3. `NAS_ONLY` 灰色展示，只显示下载；来源不可读时禁用并提供“前往数据质量”。
4. `OBJECT_REPAIR_REQUIRED` 使用异常状态，禁止访问并提供修复入口。
5. 增加复制/剪切/粘贴、多选操作和回收站入口。
6. 目录按层加载、文件服务端分页、搜索服务端执行；禁止客户端全量切片伪分页。
7. 操作后只刷新受影响目录、详情和面包屑，不整页重载。
8. 移除普通界面中“真实 NAS”“NAS fallback”等技术文字，只保留用户可理解的状态和动作。
9. 手机端目录使用抽屉、操作使用底部面板，锁定设备宽度。

## 9. Task 7：隔离验收

### 专项脚本

- 新增：`scripts/dev/check-m3y5c-object-primary-file-manager.sh`

脚本必须先绑定 `18184 + 隔离 schema + 一次性 MinIO + 临时 NAS 目录`，在任何 SQL、fixture 或 cleanup trap 前 fail-closed。

### 场景

1. 混合项目含 `OBJECT_STORED`、可读 NAS_ONLY、不可读 NAS_ONLY 和对象修复项。
2. 残留 NAS_ONLY 不阻塞 object file 的改名、移动、复制、回收和恢复。
3. 改名/移动/回收前后 MinIO object key、checksum 和字节不变。
4. 可读 NAS_ONLY 下载及 Range 成功；预览、写命令和路径泄露失败。
5. NAS_ONLY binding 漂移、源文件变化、NAS 断开后旧票据失败。
6. 跨项目、撤权、账号停用、项目停用、回收和祖先回收拒绝。
7. 目录复制、文件复制、幂等重试和并发 row version 只有一个赢家。
8. 3,000+ 文件分页、搜索和逐层目录查询不返回全量正文。
9. 桌面 1440、手机 390、iPad 820 无横向溢出，核心操作可完成。
10. API、页面和日志敏感词扫描不出现路径、bucket、object key、storage URI、token、secret 或 SQL。

### 必跑回归

- 后端完整 `clean test package`。
- 前端测试、typecheck 和 production build。
- M3Y-5A、M3Y-5A2、M3G-8、file-access、对象化队列回归。
- fresh V1→V71 与 V70→V71 MySQL 8.4。
- 正式 `8080`、正式数据库、正式 MinIO、Autopilot 和 NAS 指纹前后只读一致。

## 10. 正式推广门禁

本计划完成只代表候选具备推广条件，不自动切换正式环境。

正式推广顺序：

1. 选择一个对象覆盖率高、目录冲突为零的真实项目。
2. 只读预览并保存统计。
3. 暂停该项目文件写入窗口，执行一次提升事务。
4. 抽查对象预览、Range 下载、改名、移动、复制、回收和恢复。
5. 核对 NAS 原文件 size/mtime、MinIO object key/checksum 不变。
6. 观察至少一小时，无 P0/P1 后扩大到下一批项目。

任何项目提升失败只回滚该项目能力开关，不停止对象化 Worker，不修改其他项目。

## 11. 完成定义

- 已对象化文件不再被同项目 NAS_ONLY 阻塞。
- NAS_ONLY 灰色且仅在来源可读时受控下载。
- 对象文件具备完整基础文件管理能力。
- 所有用户操作只改变 MySQL 逻辑关系或新增不可变对象版本。
- NAS 原文件零移动、零删除、零改名、零覆盖。
- 历史项目可幂等预览和提升。
- 隔离专项和规定回归无 P0/P1。
- 每个功能提交可独立回滚，未混入并行报告或其他产品批次。
