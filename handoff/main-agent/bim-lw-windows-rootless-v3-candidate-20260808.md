# BIM-LW Windows Rootless Worker V3 集成交接

## 1. 裁决

当前状态：

```text
WINDOWS_WSL_ROOTLESS_HELPER_IFC_8_PLUS_1_PASS
CODE_CANDIDATE
WORKER_OFF
RETRY_OFF
NOT_RELEASED
```

本批已证明 Windows 工作站可以通过 SSH 管理，在专用 WSL2 发行版中使用
rootless Docker 完成 IFC 轻量化，导出精确 8 个业务产物和 1 个 manifest，
并按与平台一致的清理授权/回执协议删除 attempt 工作区。工作站只承担临时计算，不保存
平台 READY 正本。

本批没有连接正式 MinIO，没有领取正式任务，没有创建正式 READY，也没有
开启正式 Worker 或 Retry。

## 2. 代码基线与提交范围

- 候选分支：`codex/bim-lw2-e1-exporter-20260807`
- 主线基线：`6785d8a5cfdb4be03b9d752287c2d6c6e4d56bdd`
- V3 Worker 安全修复：`5c026c1e`
- 远程 Worker 台账顺延：`b634b9f4`
- 初版交接证据：`8a71ed2a`
- 干净回归夹具修复：`1734a75e`
- 代码集成范围：`6785d8a5..1734a75e`
- 备份指针：`codex/bim-lw2-e1-exporter-pre-main-20260808`

不能只摘取最后两笔提交；Windows Worker、协议、远程网关、组合 IFC 镜像和
持久化台账之间存在前置依赖。应在干净 worktree 中按完整提交链集成。

主线已经使用 `V87__project_display_identity.sql`，因此本批远程 Worker 台账
由 V87 顺延为：

```text
V88__bim_worker_remote_gateway_ledger.sql
```

V88 没有改写 V87，也没有改变远程台账的表结构，只调整迁移编号、对应测试、
验证脚本和代码注释。

## 3. 已完成能力

Windows 服务链：

1. 通过 mTLS 协议注册节点、心跳、领取单一 attempt，并执行排空。
2. 通过 DataHub 受控 Range 接口下载一个精确 MinIO 模型版本。
3. 在本地私有 attempt 目录校验文件大小、SHA-256、格式和不可变身份。
4. 由 WSL rootless Docker 启动 digest 固定的组合 IFC 转换镜像。
5. 导出以下 8 个业务产物及独立 `manifest.json`：
   - `model.frag`
   - `properties.json`
   - `relations.json`
   - `component-index.json`
   - `model-metadata.json`
   - `quality-report.json`
   - `thumbnail.png`
   - `preview.png`
6. 通过 DataHub 分段上传，平台完成发布后才允许本地清理。
7. 清理采用 `QUARANTINED → DELETED → ACKNOWLEDGED` 两阶段回执，崩溃后可继续。

V3 额外关闭了三个恢复问题：

- 已经导出成功但 Windows 在读取包前崩溃时，重启后先查询 Helper 状态，直接
  重放已有包，不再错误重复执行 `run` 或撤销有效 attempt。
- `docker cp` 的 stderr 限制为 64 KiB，超限立即终止；Docker 子进程不继承
  `DOCKER_HOST`、`DOCKER_CONTEXT` 等环境重定向。
- 即使测试或自定义心跳依赖全部同步完成，心跳循环每轮也会让出调度机会，
  不会饿死排空、停止或取消流程。

## 4. 实际验证证据

### 4.1 Windows / WSL 合成 IFC 真转换

- 节点：`192.168.1.37`
- WSL：`ZhuoyuBimWorker`
- WSL 用户：`bimworker`（UID 1000，非 root）
- Docker：rootless Docker `29.7.2`
- 镜像：
  `zhuoyu/bim-lw-composite-ifc@sha256:526420930b43235daae250f946268534b222769482de3c6af177c7fe4f43ba78`
- 合成 IFC SHA-256：
  `a167864a3bd06d2a944db790078c7df86fddd57612734725e10ddd06575fcee8`
- 合成 IFC 大小：`1039` 字节
- canonical config SHA-256：
  `de26a1ebff3a1e1149c38569e2bf2c64fea7f314e46fb9a4eef4b7b5e356bdb8`
- manifest SHA-256：
  `ac635007645f4248b76fce42b334f144b99372ba9aa2f9b550504931be60d58c`
- inventory digest：
  `a4e71549c5ce6493d8ec5d0bdcd7c0efff51629763ccb5e5dcff604909a8586f`
- 缩略图：`512 × 512`
- 预览图：`1600 × 900`
- 最终结果：精确 8+1 成员、成员 SHA/大小与 manifest 一致，清理状态完整。

验收后：候选容器 `0`、候选 volume `0`、active/quarantine attempt 工作区 `0`。
转换镜像及合成 IFC 夹具保留，用于以后重复验证。

### 4.2 自动化测试

| 门禁 | 结果 |
|---|---:|
| Python WSL Helper | 95 项；94 通过，1 项仅 Linux 条件跳过 |
| .NET 解决方案（Linux SDK 容器） | 363/363 |
| Windows 原生服务循环 | 24/24 |
| Windows 原生 WSL 适配器 | 36/36 |
| 后端干净完整 Maven reactor | 2735 项；2634 执行通过，101 条件跳过，0 失败/错误 |
| V88 MySQL 8.4 门禁 | 6/6 |

V88 实库门禁同时完成：

- fresh：`V1 → V88`
- upgrade：`V87 → V88`
- Flyway：最高 V88，失败 0
- 远程网关台账：16 张表
- 一次性 MySQL 容器和数据库已清理

Windows 全服务项目另做了一次无 Service SID 的原生探测：150 项中 123 通过，
27 项因未配置正式 Windows Service SID / NTFS ACL 而 fail-closed。这不是放行
证据；W1 部署验收必须在专用 Windows 服务身份和磁盘策略配置后重新执行。

### 4.3 最终证据刷新

2026-08-08 21:04–21:10（Asia/Shanghai）在候选分支重新执行：

```bash
cd backend && ./mvnw -f pom.xml clean test
cd .. && scripts/dev/check-bim-worker-v88-remote-ledger.sh
python3 -m unittest discover \
  -s workers/windows-bim-node/tests/wsl -p 'test_*.py' -v
python3 -m py_compile \
  workers/windows-bim-node/wsl/ifc_helper.py \
  workers/windows-bim-node/composite-ifc-worker/entrypoint/convert_ifc.py
docker run --rm \
  -v zhuoyu-bim-node-nuget:/root/.nuget/packages \
  -v "$PWD/workers/windows-bim-node:/workspace" \
  -w /workspace mcr.microsoft.com/dotnet/sdk:8.0 \
  dotnet test Zhuoyu.Bim.WorkerNode.sln \
  --configuration Release --maxcpucount:1 --nologo --verbosity minimal
```

干净 Maven 首次复核暴露了两个旧测试夹具问题：协同配置测试错误依赖 YAML
块的相邻顺序；远程网关对象图使用了没有 DataSource 的空 JDBC Mock。两项均
只影响测试可信度，不改变正式配置或生产运行逻辑；修复提交为 `1734a75e`。
随后完整后端共 `2735` 项，其中 `2634` 项执行通过、`101` 项条件跳过，
失败/错误为 `0`。V88 脚本在一次性 MySQL 8.4
中执行 `6/6`，无跳过，并在退出前清理数据库和容器。

本节是可重复的代码与迁移证据；Windows Service SID、NTFS、DPAPI、Job
Object、真实 mTLS 和真实平台 IFC 流程仍属于下述 W1 门禁，不能由 Linux SDK
结果替代。

## 5. 清理与正式环境复核

本轮 Windows/WSL 临时源码包、测试包和 attempt 目录已从工作路径移入精确命名
的本地隔离回收目录；它们不再被 Worker、Docker 或测试进程使用。Mac 的两个
临时 tar 也已移入废纸篓。Windows `dotnet` 测试进程为 0，Mac 候选端口
`18184`、`18185`、`13326` 均已释放。

2026-08-08 最终只读复核：

- 正式 `8080`：`UP`
- PID：`85082`
- 正式 JAR：`delivery-app-v87-6785d8a5.jar`
- JAR SHA-256：
  `c0cb1321493c8c46a99eae06ea7dd586082bf9e652bb75a5abac918e1f3206b4`
- 正式 Flyway：`V87`，失败 `0`
- V88 远程网关表：`0`
- `DELIVERY_BIM_LW_ACTIVATION_WORKER=false`
- `DELIVERY_BIM_LW_ACTIVATION_RETRY=false`

## 6. 后续集成与放行门禁

MainAgent 后续若决定集成，应执行：

1. 在干净 main worktree 同步完整候选链，并重算当时最高 Flyway 版本；若 V88
   已被占用，只能继续顺延，禁止改写已执行迁移。
2. 在固定候选环境执行 V88 实库升级、完整后端、OpenAPI 与 DataHub 回归。
3. 为 Windows 节点配置专用 Windows Service SID、NTFS ACL、BitLocker、校时、
   key-only SSH 和正式 mTLS 证书，再重跑 W1。
4. 使用一个已对象化的真实 IFC，通过候选 DataHub Range 下载、Windows 转换、
   候选 MinIO 上传、READY 发布、Viewer Range 复读和本地清理，形成真实平台 E2E。
5. 只有上述门禁通过后，才可另行批准小规模灰度；Worker 和 Retry 继续默认关闭。

因此当前可以称为“Windows rootless IFC Worker 完整代码与合成 IFC 候选通过”，
不能称为“已接正式平台”“已生成正式 READY”或“已发布”。
