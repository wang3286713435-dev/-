# COLLAB-BIM-V1A BASE-0 / CONTRACT-0 集成报告

日期：2026-07-21
结论：`BASE-0`、`CONTRACT-0` 与本轮共享窄提交已完成；这是 **18184 隔离候选通过**，不是正式发布。

## 1. 主线提交

| 能力 | main 提交 | 说明 |
| --- | --- | --- |
| M3Y-5A / V55 | `c3f90ef46b71a4f90845695438d6e21869923316` | 对象主存与逻辑目录代码候选；核心专项通过，但 M3Y-5A 独立正式验收仍在 F1 返工 |
| 协同候选摘取 | `5be2c6bf498fabf7f2841e4da540b8aa3100abdf` | 来源 `1f4053e281f03cdfe263d5254b991148d22c6371`；权限保护、负责人实时复核、工程树门面和前端契约 |
| V56-V58 | `54ad0362a20ed18fe58706aa802d6cdc7da00e5d` | 协同 BIM V1A expand、保守回填与 constraints |
| Gateway 与共享契约 | `1e78c289067e2c3954505d6f8e487291e4e0184b` | 工程树 Gateway、精确 Core 白名单、Java/TypeScript DTO 与错误契约 |

候选 `1f4053e` 的父提交已核对为 `65be324ce2a6de49459cec1d1bd85d55c53df2b3`。候选本身不含 Flyway、共享模块或正式发布改动。

## 2. V52 之后迁移归属

| Flyway 版本 | Owner / 用途 |
| --- | --- |
| `V52` | miniapp-v1 mobile foundation |
| `V53` | miniapp upload hardening |
| `V54` | miniapp BIM source object version |
| `V55` | M3Y-5A object-primary logical directory |
| `V56` | COLLAB-BIM-V1A expand |
| `V57` | COLLAB-BIM-V1A conservative backfill and exact role reconcile |
| `V58` | COLLAB-BIM-V1A project-scoped constraints |

这些版本已经冻结。协同分支不得重新编号、复制或修改 `V52-V58`。

## 3. 协同分支同步白名单

协同分支只允许同步以下两个 main 窄提交：

1. `54ad0362a20ed18fe58706aa802d6cdc7da00e5d`：V56-V58。
2. `1e78c289067e2c3954505d6f8e487291e4e0184b`：工程树 Gateway 与共享契约。

不得同步未列入白名单的 main 宽提交，也不得借同步动作切换正式 `8080`、推进正式数据库或发布静态站点。

## 4. 18184 隔离验证

- 后端 clean package：通过；`delivery-collaboration` 292 项测试通过，2 项环境条件跳过。
- 后端完整测试：通过；`delivery-app` 11 项测试通过。
- 协同前端：180/180 测试通过，typecheck 与 build 通过。
- 数据中台前端：build 通过；仅保留既有 chunk size warning。
- INT-BE-1 候选门禁：`PASS=34 FAIL=0`。
- 快照隔离库：迁移至 `58:58`；`V52-V58` 均成功。
- fresh 空库：迁移至 `58:58`。
- V57：生成 45,025 条可证明的非模型 revision/object 绑定；模型自动回填为 0。
- 角色 reconcile：PARTICIPANT 缺失 0、超额 0；PROJECT_OWNER 缺失 0；外部资产权限 0。
- V58：8 个项目级外键存在；跨项目负向插入被拒绝。
- 工程树：项目 503 返回 1 个根展示节点、11 个可见节点，不返回 ROOT 或底层路径。
- 项目隔离：503 workspace 请求 504 工程树返回 403；失效旧会话返回 401。
- 候选进程、隔离 schema、账号及临时状态均已清理。

## 5. 正式环境边界

- 未停止、替换或重启正式 `8080`。
- 未推进正式数据库 Flyway。
- 未修改正式静态站点或 Nginx。
- 正式 `8080`、正式数据库关键快照和项目 518 数据在验证前后保持不变。

## 6. 后续状态

BASE-0 / CONTRACT-0 完成只表示共享底座与协议已经冻结。文件上传、模型版本、Viewer 绑定、经营页面和真实模型浏览器验收仍属于后续任务，不能表述为 COLLAB-BIM-V1A 已整体完成或已发布。
