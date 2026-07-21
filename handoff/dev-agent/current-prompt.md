# M3Y-5A 开发 Prompt：对象主存不变量与逻辑目录基线

## 1. 批次定位

M3Y-4 已完成产品验收，并已由主 agent 正式发布统一 JAR、应用 V50/V51、启动全项目对象化 Autopilot。正式 worker 会继续在 `8080 + delivery_platform` 后台运行。

本批只实现 M3Y-5 的第一小批：

1. 新进入平台的文件必须以 MinIO active object version 作为正式文件本体；
2. 项目文件夹和文件位置由 MySQL 逻辑目录关系表达；
3. 对象化文件的重命名、移动和软删除不复制、不改名、不删除 MinIO 原始对象；
4. 新项目初始化后具备逻辑根目录和对象存储命名空间，不依赖员工先在 NAS 创建真实目录。

本批不实现 multipart 断点续传。multipart upload session、分片状态和过期 part 清理由后续 `M3Y-5B` 单独开发。

## 2. 当前正式基线与隔离红线

- 当前 main 基线至少包含：
  - `f981417`：M3Y-4 产品能力；
  - `8480bec`：M3Y-4 收口文档；
  - `e753224`：葛兰岱尔 Viewer 静态资源同源代理兼容修复。
- 正式统一 JAR：`delivery-app-unified-m3y4-e753224-530a54a426da.jar`。
- 正式 `8080`、正式 MySQL `delivery_platform`、NAS 挂载和后台 Autopilot 正在运行。

开发与测试必须：

- 使用 `18185 + 隔离 schema + 受限账号 + 一次性 MinIO + /tmp 源文件`；
- 在任何 SQL、fixture、trap、cleanup 之前绑定并验证隔离数据库；
- 不停止、替换、重启正式 `8080`；
- 不暂停、继续、tick、取消或修改正式 Autopilot；
- 不向正式数据库应用新迁移；
- 不读取、移动、删除、改名或覆盖真实 NAS 文件；
- 不修改正式静态站点、launchd、Tailscale、Cloudflare 或云端代理。

如果候选环境无法可靠隔离，必须 fail-closed 并报告，不得退回正式环境验证。

## 3. 先做代码与数据模型审计

开发前先列出并审计：

- 全部文件上传入口；
- `data_file_resources`、`data_storage_objects`、`data_file_object_versions` 的写入链路；
- `data_nas_directory_records`、`logical_path` 和文件管理目录树的现有用途；
- 项目新建时工程树根节点、对象存储占位和目录初始化逻辑；
- 文件重命名、移动、回收站、恢复和永久删除的现有 NAS 行为；
- file-access 的 active object version 读取规则。

在报告中写清楚哪些能力复用、哪些必须扩展。不要在未理解现有模型时新建第二套平行文件系统。

## 4. 必须实现

### 4.1 对象主存不变量

建立一个后端统一服务或领域入口，保证平台创建正式文件时满足：

```text
权限校验
-> 校验项目与逻辑目录
-> 上传 MinIO 临时对象或受控对象
-> 校验 size + SHA-256
-> 写 data_file_resources
-> 写 data_storage_objects
-> 写 active data_file_object_versions
-> 提交逻辑目录关系
-> 返回成功
```

必须满足：

- 任一步失败不得留下“页面可见但没有可读 active object version”的正式文件；
- MinIO 不可用时 fail-closed，不静默写回 NAS 主链路；
- 新文件必须有稳定 `assetUuid`、对象版本、size、SHA-256、content type 和审计；
- object key 必须 opaque，不含项目名、文件名、用户名或 NAS 路径；
- 不把 multipart ETag 当 SHA-256；
- 重复请求必须幂等，不产生重复 active object version；
- 现有历史 `NAS_ONLY` 文件仍按当前受控 fallback 使用，不能在本批强行伪装成对象主存。

统一审计所有现有上传入口。旧路由可以兼容，但最终必须收敛到同一个对象优先服务，不能有某个入口仍直接把新正式文件写成 `NAS_ONLY`。

### 4.2 逻辑目录基线

优先复用现有目录表和 `logical_path`；只有现有结构无法表达对象主存目录时，才允许新增通用逻辑目录表。

逻辑目录至少应表达：

- `projectId`；
- 稳定目录 ID；
- 父目录 ID；
- 目录名称；
- 同级排序；
- active / tombstone 状态；
- 创建人、更新人和时间；
- 根目录唯一约束；
- 同一父目录下的重名约束。

文件与目录必须通过稳定 ID 建立关系。前端显示路径可以动态计算，但不得把对象 key 或 NAS 绝对路径当作业务目录主键。

### 4.3 新项目初始化

复用 PLM-1 项目创建流程，新增项目成功时必须原子完成或可补偿地完成：

- 项目台账；
- 创建人项目管理员权限；
- 工程树根节点；
- 逻辑文件根目录；
- 对象存储命名空间/工作区记录。

不要求在 NAS 创建真实项目目录。对象存储不可用时，不得返回“对象主存已就绪”的假成功状态；项目本身是否允许创建以及如何补偿，要用清晰状态说明并写测试。

### 4.4 对象文件的逻辑操作

对 `OBJECT_STORED` 文件实现或收口：

- 重命名：只更新文件业务名称/逻辑关系；
- 移动：只更新逻辑目录关系；
- 新建文件夹：只创建逻辑目录节点；
- 移入回收站：写 tombstone/软删除和审计；
- 恢复：恢复逻辑关系；
- 永久删除对象：本批禁止。

操作前后必须证明：

- active object version ID 不变；
- storage object ID 不变；
- bucket/object key 不变；
- 对象 size/checksum 不变；
- 不调用 MinIO copy/remove；
- 不触碰 NAS 文件。

对仍为 `NAS_ONLY` 的历史文件，暂时保留现有兼容行为并明确区分，不得把旧 NAS 物理操作偷偷改造成未经验证的逻辑操作。历史目录全面切换留给后续 M3Y-5C。

### 4.5 读取与兼容

- `OBJECT_STORED` 的预览、下载和转换继续只读 active object version；
- 对象副本异常不得静默 fallback NAS 冒充成功；
- `NAS_ONLY` 历史文件继续使用显式 `LEGACY_NAS` 受控读取；
- 旧文件管理路由和书签不白屏；
- 前端不得展示真实 NAS 路径、bucket、object key、storage URI 或内部凭据。

本批前端只做支持新契约所需的最小改动，不重新设计文件管理 UI，不新增说明书式页面。

## 5. 建议接口

命名可按现有代码风格调整，但语义需一致：

- `GET /api/data-steward/projects/{projectId}/logical-directories`
- `POST /api/data-steward/projects/{projectId}/logical-directories`
- `PATCH /api/data-steward/projects/{projectId}/logical-directories/{directoryId}`
- `POST /api/data-steward/projects/{projectId}/files/{fileId}:move`
- `POST /api/data-steward/projects/{projectId}/files/{fileId}:rename`
- 现有上传路由继续兼容，但内部必须走统一对象优先写入服务。

所有写接口必须有：

- 项目权限；
- `confirmed=true`（重命名、移动、回收站等现有需要确认的动作继续保持）；
- 审计；
- 项目与资源归属校验；
- 后端防跨项目约束；
- 业务化错误，不返回 SQL/raw row/底层定位。

## 6. 数据库迁移

- 当前集成基线迁移最高为 V54；V52-V54 已固定归属小程序技术候选，不得重编号、覆盖或复用。
- M3Y-5A 的正式迁移号固定为 `V55__m3y5a_object_primary_logical_directory.sql`。开发工作区中曾出现的同名 V52 草稿必须在提交前重命名为 V55，并同步修正测试与脚本引用。
- 不修改 V34、V36、V45 至 V51 或任何已执行迁移。
- 必须验证：当前迁移链、临时空库全量迁移、候选升级迁移。
- 新表/字段需要唯一键、项目外键、软删除与查询索引；不要预建 M3Y-5B multipart 表。

## 7. 专项脚本

新增：

`scripts/dev/check-m3y5a-object-primary-logical-directory.sh`

至少验证：

1. 新项目创建后有且仅有一个逻辑根目录和工程树根节点。
2. 新上传文件生成 `assetUuid + storage object + active object version + logical directory relation`。
3. MinIO 不可用时上传失败且不产生可见正式文件。
4. 重复上传请求幂等，不产生重复 active object version。
5. `OBJECT_STORED` 文件重命名前后 object ID/key/checksum 不变。
6. `OBJECT_STORED` 文件移动前后 object ID/key/checksum 不变。
7. 新建目录不创建 NAS 目录或 MinIO 空对象。
8. 软删除/恢复只改变逻辑状态，不删除对象。
9. 跨项目目录、文件或移动请求被拒绝。
10. 查看者不能写；有对应权限的项目参与者/管理员按权限矩阵操作。
11. file-access 仍能预览/下载移动或改名后的对象文件。
12. 历史 `NAS_ONLY` 文件仍有明确兼容状态，未被误标为 `OBJECT_STORED`。
13. API/前端响应不泄露 `/Volumes`、`smb://`、`nas://`、bucket、object key、storage URI、SQL、raw row、token、secret。
14. 测试结束后隔离 schema、账号、MinIO、临时文件和候选进程全部清理。
15. 正式 `8080`、正式数据库、正式 Autopilot 状态、真实项目 518、NAS 文件和静态站点前后一致。

## 8. 必跑回归

- 后端完整 test / package；
- 前端 build；
- M3Y-5A 专项；
- M3Y-4：`30/0`；
- M3Y-3：`27/0`；
- M3Y-2B：`52/0`；
- M3Y-1：`47/0`；
- M3X-Q：`43/0`；
- M3G-8：`7/0`；
- file-access：`18/0`；
- PLM-1 项目生命周期；
- INT-BE / collaboration 安全回归；
- `git diff --check`、`git diff --cached --check`。

候选脚本不得为了通过测试暂停或操作正式 Autopilot。

## 9. 禁止事项

- 不实现 M3Y-5B multipart upload session。
- 不实现 M3Y-6 双备份、恢复演练、产物复用或 NAS 退役。
- 不物理删除、移动、改名或覆盖真实 NAS 文件。
- 不删除 MinIO 原始对象，不清理历史对象版本。
- 不把全平台历史目录一次性迁移到新逻辑目录。
- 不做 BIM-LW2、正文解析、向量索引或 Hermes 正文问答。
- 不修改协同平台产品代码、权限模型或正式发布配置。
- 不新增无关页面，不堆叠技术字段和教程文案。
- 不创建 commit；由主 agent 复核、测试 agent 验收后统一收口。

## 10. 交付要求

完成后更新：

- `handoff/dev-agent/latest-report.md`

报告必须包含：

- 上传入口审计清单；
- 复用/新增的数据模型及原因；
- 对象主存不变量如何保证事务和补偿；
- 逻辑目录操作前后 object version 不变的证据；
- 迁移与隔离测试证据；
- 未完成项明确列为 M3Y-5B / M3Y-5C / M3Y-6；
- 精确暂存文件清单。

只暂存本批产品、迁移、脚本和开发报告；不要纳入测试 agent 报告、DB-BASE/Hermes 草稿、正式部署文件或其他并行改动。
