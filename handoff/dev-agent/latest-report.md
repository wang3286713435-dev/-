# M3Y-5A 对象主存不变量与逻辑目录基线开发报告

更新时间：2026-07-21（Asia/Shanghai）

## 1. 本轮目标与结论

本轮完成 M3Y-5A 候选实现：新文件正文以 MinIO active object version 为正式本体，MySQL 维护项目逻辑目录；对象文件的重命名、移动、软删除和恢复只修改逻辑关系，不复制、改名或删除 MinIO 对象。新项目创建时同时建立项目、创建人管理员角色、工程树根、逻辑文件根和对象工作区。

本轮只形成隔离候选开发结果，不自行宣布收口或正式发布。多分支集成门禁已将本批迁移从 V52 重编号为 V55；V55 未应用到正式数据库，正式 `8080` 仍运行 M3Y-4 统一 JAR。

## 2. 开发前审计

### 上传与写入入口

- `POST /api/data-steward/projects/{projectId}/nas/files`：当前真实文件字节上传入口，已收敛到对象主存写入。
- PLM-1 项目创建：原有对象存储 marker 写入被复用，并补齐逻辑根目录和 workspace 原子关系。
- `POST /api/data-steward/projects/{projectId}/file-resources`：仍是历史目录元数据登记接口，不接收文件正文，不被伪装成新正式文件上传。
- NAS scan / objectification queue：继续服务历史 `NAS_ONLY` 文件受控对象化，不属于本批新文件上传。
- CSV/profile 等导入：只导入结构化业务元数据，不作为文件本体上传入口。

### 复用模型

- 继续复用 `data_file_resources`、`data_storage_objects`、`data_file_object_versions`，没有新建第二套文件版本系统。
- 继续复用 `data_nas_directory_records`，将其扩展为可同时表达 `LEGACY_NAS` 与 `LOGICAL_OBJECT`。
- 继续复用 file-access 的 active object version 读取规则；`OBJECT_STORED` 读取异常不会静默回退 NAS，历史 `NAS_ONLY` 仍明确为 `LEGACY_NAS`。

## 3. 数据模型与迁移

新增 `V55__m3y5a_object_primary_logical_directory.sql`，未修改任何旧迁移。V52-V54 已由主 agent 冻结给小程序 schema 基线。

- `data_nas_directory_records` 新增稳定父子关系、排序、目录模式和根节点标识。
- `data_file_resources` 新增 `logical_directory_id` 与逻辑回收站关联字段。
- 新增 `data_project_storage_workspaces`，记录项目对象工作区、逻辑根和 marker 对象。
- 新项目写入 `OBJECT_PRIMARY / READY`；现有项目只回填 `LEGACY_HYBRID / LEGACY_COMPATIBLE`，不强制迁移历史目录或文件。
- 同级文件名、项目 workspace、namespace、父子查询和软删除查询均有唯一键或索引。
- 逻辑子树 SQL 对 `%`、`_`、`!` 做 LIKE 转义，避免特殊字符目录误匹配其他子树。
- 未新增 M3Y-5B multipart session/part 表。

迁移证据说明：开发候选曾在旧编号 V52 下通过，但该结果未作为收口证据。多分支门禁重编号为 V55 后，已在包含 V52-V54 的当前基线上重新完成候选升级和空库 V1 -> V55。首次重打包发现 Maven `target` 残留已删除的旧 V52 资源，执行 `clean package` 后确认统一 JAR 只包含小程序 V52-V54 与本批 V55；正式库 Flyway 始终未变化。

## 4. 对象主存不变量

新文件链路为：

`项目权限 -> 逻辑目录校验/行锁 -> MinIO 流式上传 -> size 校验 -> 重新读取对象计算 SHA-256 -> 文件/对象/active version/逻辑关系事务提交 -> 审计`

关键保证：

- object key 使用 `objects/<2 hex>/<32 hex>` 随机 opaque 结构，不含项目名、项目 ID、文件名、用户名、checksum 或 NAS 路径。
- 不把 ETag 当 SHA-256；上传后重新流式读取对象校验 SHA-256。
- 数据库事务失败时，通过 transaction synchronization 只补偿删除本次尚未提交的新 opaque 对象。
- MinIO 写入或校验失败时，不创建页面可见文件，不回退为 `NAS_ONLY`。
- 同目录同名且 size/checksum 一致时返回原文件；同名内容不同返回冲突，不生成重复 active version。
- 项目初始化失败时回滚项目、角色、工程树、逻辑根和 workspace，并补偿未提交 marker。
- 补偿删除是 best effort；即使底层删除失败，也不会留下可见数据库文件，后续孤儿对象治理留给专门批次。

## 5. 逻辑目录与对象操作

新增逻辑目录查询、创建和更新接口：

- `GET /api/data-steward/projects/{projectId}/logical-directories`
- `POST /api/data-steward/projects/{projectId}/logical-directories`
- `PATCH /api/data-steward/projects/{projectId}/logical-directories/{directoryId}`

对象文件与目录操作：

- 新建文件夹只写 MySQL，不创建 NAS 文件夹或 MinIO 空对象。
- 重命名只更新业务名称和逻辑路径。
- 移动只更新稳定目录 ID 与逻辑路径。
- 文件/目录移入回收站使用 scoped quarantine ID 写 tombstone。
- 恢复只恢复相同 quarantine ID 对应的数据，避免误恢复其他回收站项。
- 永久删除对象未开放。
- 所有写操作继续校验项目归属、项目角色和 `confirmed=true`；跨项目 ID 请求被后端拒绝。

专项在重命名、移动、软删除、恢复前后验证 active object version ID、storage object ID、bucket/object key、size、checksum 均不变；一次性 MinIO 对象数也未因逻辑操作变化。

## 6. 前端最小适配

- API 类型补齐逻辑目录、对象工作区状态和全部确认字段。
- 文件管理器根据 `OBJECT_PRIMARY_LOGICAL` 与 `LEGACY_NAS` 区分写入模式。
- 对象主存上传文案明确正文写入 MinIO，不在真实 NAS 目录生成文件。
- 历史 NAS 写操作仍受原灰度、角色、目录白名单和审计约束。
- 未重做文件管理 UI，未暴露 bucket、object key、storage URI 或真实 NAS 路径。

## 7. 脚本与回归维护

- 新增 `check-m3y5a-object-primary-logical-directory.sh`，只使用 `18185 + 隔离 schema + 受限账号 + 一次性 MinIO + /tmp`。
- M2A/M2B/M2G 兼容脚本补齐 `confirmed=true`，与新写接口契约一致。
- PLM-1 脚本改为候选数据库 fail-closed 绑定，并验证对象 workspace 与唯一逻辑根。
- M3Y-4 脚本适配“正式 Autopilot 正在运行”的当前基线：只暂停候选副本、排除候选快照旧 NAS_ONLY 调度干扰；公平性验证比较首轮项目集合，不依赖定时器毫秒级固定顺序，并在失败时输出脱敏诊断值。正式 Autopilot 未被暂停或操作。
- M3Y-5A 专项在一次性 MinIO 在线期间内嵌 PLM-1 与 file-access 回归，避免误用正式对象库。

## 8. 验证结果

### 构建与测试

- `./mvnw -pl delivery-app -am test`：全 reactor `BUILD SUCCESS`；collaboration 273 个测试，0 失败、0 错误、2 个环境条件跳过；本批 `ObjectPrimaryObjectKeyTest` 同轮通过。
- `./mvnw -pl delivery-app -am clean package -DskipTests`：通过；JAR 迁移资源确认只有 V52、V53、V54、V55 各一份。
- `ObjectPrimaryObjectKeyTest`：1/0。
- `corepack pnpm --dir frontend build`：通过，仅有既有 Vite 大 chunk 警告。
- 修改过的 shell 脚本 `bash -n`：通过。

### 隔离候选与专项

- INT-BE / collaboration 统一候选：`PASS=34 FAIL=0`。
- M3Y-5A：`PASS=29 FAIL=0`。
- PLM-1：`PASS=11 FAIL=0`。
- Phase2 file-access：`PASS=18 FAIL=0`。
- M3Y-4：首次运行在定时轮巡公平性处出现一次时序抖动；未放宽断言，增加失败诊断后用全新隔离候选复跑为 `PASS=30 FAIL=0`。
- M3Y-3：`PASS=27 FAIL=0`，包含 2 GiB 流式对象化和 Range 读取。
- M3Y-2B：`PASS=52 FAIL=0`。
- M3Y-1：`PASS=47 FAIL=0`。
- M3X-Q：`PASS=43 FAIL=0`。
- M3G-8：`PASS=7 FAIL=0`。
- M3Y-2B-F1 候选数据库门禁：`PASS=39 FAIL=0`。
- HO-1 空库 V1 -> V55：`PASS=13 FAIL=0`。
- `git diff --check`、`git diff --cached --check`：通过。

所有候选进程、schema、受限账号、一次性 MinIO、临时对象和 `/tmp` 夹具均已清理。

## 9. 正式环境与安全边界

- 正式后端：`127.0.0.1:8080`，health=`UP`，PID `91558`。
- 正式 JAR 仍为 `delivery-app-unified-m3y4-e753224-530a54a426da.jar`，未替换、未重启。
- 前端 `0.0.0.0:5173` 保持运行，HTTP 200。
- V55 未应用到正式库；正式 Flyway、项目 518、Autopilot 状态和正式静态输出在候选前后一致。
- 未读取、移动、删除、重命名或覆盖真实 NAS 文件；只使用 `/tmp` 测试源文件。
- 未删除已提交 MinIO 对象，未实现永久删除。
- 禁出扫描未发现 `/Volumes`、`smb://`、`nas://`、`storage_path`、`storage_uri`、bucket、object key、SQL、raw row、token、secret 真值泄露。
- 未修改 `docs/**`，未改 Hermes、BIM、parser、indexing、协同产品权限或正式部署配置。

## 10. 修改文件

### 后端与迁移

- `backend/delivery-app/src/main/resources/db/migration/V55__m3y5a_object_primary_logical_directory.sql`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/application/AssetApplicationService.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/application/CatalogApplicationService.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/nas/application/ControlledNasApplicationService.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/nas/controller/ControlledNasController.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/nas/controller/LogicalDirectoryController.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/nas/dto/ControlledNasDtos.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/nas/repository/ControlledNasRepository.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/nas/repository/LogicalDirectoryRepository.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/ObjectPrimaryObjectKey.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/storage/StorageService.java`
- `backend/delivery-data-steward/src/test/java/com/zhuoyu/delivery/datasteward/storage/ObjectPrimaryObjectKeyTest.java`

### 前端、脚本与报告

- `frontend/src/modules/data-steward/api/dataSteward.ts`
- `frontend/src/modules/data-steward/components/AssetProjectFileBrowser.vue`
- `scripts/dev/check-m2a-controlled-nas-write.sh`
- `scripts/dev/check-m2b-nas-write-trial.sh`
- `scripts/dev/check-m2g-nas-file-manager-polish.sh`
- `scripts/dev/check-m3y4-auto-enqueue-coverage-closure.sh`
- `scripts/dev/check-m3y5a-object-primary-logical-directory.sh`
- `scripts/dev/check-plm1-project-lifecycle.sh`
- `handoff/dev-agent/latest-report.md`

## 11. 未完成项与风险

- M3Y-5B multipart upload session、断点续传和过期 part 清理未实现。
- M3Y-5C 历史项目全目录/历史文件逻辑关系迁移未实现；现有项目继续是 `LEGACY_HYBRID`。
- M3Y-6 双备份、恢复演练、NAS 退役和物理清理未进入。
- 对象补偿删除为 best effort；极端 MinIO 故障可能留下无数据库引用的孤儿对象，但不会留下页面可见的无 active version 文件。
- 本轮未创建 commit，也未做正式发布；是否进入测试和收口由主 agent / 测试 agent 决定。

## 12. 暂存边界

只暂存上述 M3Y-5A 产品、迁移、兼容脚本和本报告。明确排除：

- `handoff/test-agent/current-prompt.md`
- `handoff/test-agent/latest-report.md`
- `handoff/main-agent/db-base-f1-migration-baseline-plan.md`
- `handoff/main-agent/平台侧Hermes智能体适配研发文档.md`

未纳入 `.claude/**`、`tmp/**`、本地日志、构建产物或正式部署文件。
