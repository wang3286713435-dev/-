# 统一项目权限：真实 MySQL 组合验收

基线：M `1130a4f5`；独立分支 `codex/simple-permissions-mysql-20261105`。

## 发现并修复

首轮真实 MySQL 8.0.39 验收 7 项中 6 项通过。管理员没有旧 `core_user_project_roles` 行时，Core 项目列表有项目，DataHub 项目列表为空：查询仍强制旧成员关联，中央权限的管理员规则无法补回已被 SQL 丢弃的记录。

修复限于 `AssetApplicationService` 与 `BimAssetRepository` 的项目候选列表、文件列表/分页计数和指定文件查询。只有 simple 模式下已验证的活动系统管理员可使用全部活动项目查询；员工继续使用成员范围，并由中央权限复核。归档/停用项目不进入管理员全局文件查询。旧方法签名默认仍执行旧关联约束，不创建额外旧角色、不改变历史角色表、不修改 NAS/Office/前端。

## 验收方式与范围

`SimplePermissionsMysqlHttpIntegrationTest` 使用真实随机独立 MySQL 数据库，执行 Flyway 至 V118，真实 Core 权限与账号仓库、项目角色查询、Collab 初始化/reconciliation、权限版本/会话撤销及 files-v2 SQL gateway。未 mock 核心权限决策。

实际控制器通过 MockMvc 验证：真实密码登录创建 Lobby Cookie/根会话；DataHub 使用同根会话签发 JWT 和真实 `JwtAuthenticationFilter`；Collab GET 使用真实 Cookie identity provider。项目进入调用真实事务服务，非伪造 workspace token。测试手工注入事务代理，未使用的 Office/NAS/消息依赖不启动。

七项组合场景：

1. 管理员没有旧项目角色，Core/DataHub 项目列表、文件列表/详情与 Collab 可访问；归档后管理员也不可访问；旧查询重载仍保持成员约束。
2. 普通员工首次进入 Collab，只有无权限条目的旧 Core ROLE 且尚无 Collab 成员行，自动关联后可访问所属项目；其他项目/全局文件查询拒绝。
3. Core 成员关联被移除后，已发 Cookie/workspace 及 DataHub 文件入口拒绝，活动 workspace 被撤销。
4. `auth_version` 改变使旧 JWT/Cookie 失效；重新登录可恢复；停用账号再次拒绝。
5. 归档项目、停用 Core 成员角色均拒绝，不遗留 Collab 归档只读例外。
6. 旧 Collab PROJECT_OWNER 不能使普通员工成为管理员；COMPANY_MANAGEMENT 非成员不能访问项目。
7. 已存明确文件读取 deny 在两端一致拒绝，撤销该限制后两端一致恢复。历史 deny 保留并提示，未擅自清除。

同时运行已有 `AssetApplicationServiceProjectCapabilityTest` 和 `BimAssetRepositoryProjectAccessTest`，检查展示字段与旧 SQL 约束兼容。

## 可重复执行

```sh
python3 scripts/dev/check-simple-permissions-mysql.py \
  --evidence /absolute/new/evidence-directory \
  --java-home /absolute/jdk-21/Contents/Home
```

只使用本地已有 `mysql:8.0.39`，新容器、新随机密码、新 schema、tmpfs、动态 loopback 端口；不拉镜像、不启动 Docker daemon、不连接正式库。runner 记录 CID/image/端口/schema，finally 核验 owner 与确切 CID 后停止自己的容器。密码只保存在 evidence/private（0700，文件 0600），不加入仓库。没有 MinIO/存储内容调用，因此未启动 MinIO。

## 耐久证据

目录：`/Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102/simple-permissions-mysql-20261105/`。

- `run-01`：红测（7 项，1 个真实管理员缺陷），完整日志/XML/fixture/database/stopped。
- `run-02`：修复后 7/7 组合测试、21/21 既有回归通过，BUILD SUCCESS。
- `run-03`：补充员工 DataHub 项目列表 HTTP 断言后的最终复跑，7/7 组合测试、21/21 既有回归通过，BUILD SUCCESS；三轮自有 MySQL 均已停止并复核。

镜像：`sha256:ccb8f749bb5e59f9f8f03bf7282c7ef27a93a1814a24f0a8a926fb4e19b7fb97`（MySQL 8.0.39）。

| 轮次 | 容器 CID | loopback 端口 |
| --- | --- | --- |
| run-01 | 44378662b0d12ae6d46d73d072c9d0ae2e79c6d84e8470f0fae618ff45e3bf14 | 55604 |
| run-02 | 90a14d48e7a931253d5a3f6c5e86a80d64b76aa5eebd449975e00a70b3989497 | 60280 |
| run-03 | 02fe3c62a80be2e87c66e0b192f83a227c3a355b8700fa4ae619d7dd1dd7bf4a | 60563 |

## 未覆盖、不可据此声称

这不是实际员工浏览器验收或正式发布：未启动完整 Spring SecurityConfig filter chain/网络服务器，未验证前端 Cookie 跨域/反向代理、真实员工账号的登录体验、CSRF 写操作完整链、实际上传/Office 预览/下载字节、WebSocket/轻量化。HTTP 读取授权与真实数据库决策通过也不能替代这些后续验收。测试中的成员移除/停用/限制变更直接操作自有 fixture SQL，用于验证读取侧即时撤权，不声称成员管理 HTTP 写接口已验收。

另有静态发现但未扩展本轮修复的范围：`BimAssetRepository` 旧模型专用列表和容量报表仍存在历史成员过滤 SQL；这些历史报表入口未经过本轮真实数据库访问范围验收，不能据本次通用文件测试宣称已全部统一。

## 后续当前菜单读取修复（root 扩展授权）

Root 确认项目首页真实依赖以下入口，不能把它们留作历史报表：

- `/api/data-steward/assets/statistics?projectId=...`：项目首屏强依赖，旧前置成员校验会直接拒绝无旧关联的管理员；其 9 类统计仍使用旧关联。
- `/api/data-steward/assets/quality/overview?projectId=...`：治理数量、扫描、风险和事件存在同类过滤。
- `/api/data-steward/projects/{id}/storage-objectification-inventory` 与全局 inventory/coverage：旧前置检查和 SQL 关联双重过滤；空平台管理员也会被 `ensureAnyProjectAccess` 拒绝。

`ProjectAssetReadScope` 从中央权限解析允许的项目 ID；普通员工只能显式读取已加入项目，管理员全局得到所有活动项目（可为空集合）。统计/治理仓库新增带已授权范围的重载，显式 SQL 模板将查询关系限制在该范围并再次排除停用/归档/删除项目；没有写入任何旧角色或成员行。旧方法签名仍走原关联范围。存储只在 inventory/coverage 读取接入该范围；共享 `ensureProjectAccess` 和所有存储写链原样保留。项目页不再计入没有项目归属的全局非标准目录数量。

新增 3 组真实 MySQL + HTTP 组合测试：管理员无旧关联时统计文件 1、12 字节、缺 checksum 1、库存文件 1，coverage 有目标项目；员工跨项目/全局拒绝且移除成员即时撤权；空平台管理员 statistics/inventory/coverage 返回 0，治理文件风险计数为 0。上述初始 7 组也继续运行。此扩展覆盖当前菜单所需统计，仍不表示 BIM 专用列表及所有历史报表已改造。


扩展结果：`run-04` 捕获并修复派生 SQL 缺少别名的兼容错误；`run-05` 最终为 **10/10 真实 MySQL + HTTP 组合场景、21/21 既有回归，BUILD SUCCESS**。两轮新增自有容器均已停止并复核。无 MinIO、无正式数据修改。

| 轮次 | 容器 CID | loopback 端口 |
| --- | --- | --- |
| run-04 | 6ae75c5ec36b4ac2500a4de10ba57dad8d3076ee85026ddc1ae1c5dc74fed4da | 63737 |
| run-05 | 50bb7758a0867157acc675913419a324b54c18a1e6566ec0a37c18114da644ad | 64336 |
