# 多分支集成门禁记录（2026-07-21）

## 结论

本门禁以 `main@65482a1` 为起点，只集成以下授权范围：

- 小程序技术候选 `debc84d` 已完成评审和完整门禁，但产品代码暂缓合入；只保留并纳入 V52-V54 三个迁移档案，编号不得复用。
- 协同 BIM-V1A 的 `618c8cb`、`7c13ac5`、`ab69830` 三个提交。

没有合并协同旧分支历史，没有发布正式环境，没有切换 `8080`，没有推进正式数据库或静态站点。

小程序产品代码暂缓的原因是：V54 有意不回填历史葛兰岱尔任务的 `source_object_version_id`，而候选查询只返回已绑定源对象版本的任务，导致历史 READY Viewer 模型在统一候选中不可见。该回归必须由小程序候选单独修复并重新通过门禁，不能在本次集成中用伪造绑定或测试数据绕过。

## Flyway 编号冻结

| 版本 | Owner | 用途 |
| --- | --- | --- |
| V51 | M3Y-4 | 巡检自动入队与 Autopilot |
| V52 | MINIAPP_SCHEMA | 小程序移动端基础迁移档案；产品代码暂缓 |
| V53 | MINIAPP_SCHEMA | 小程序上传安全加固迁移档案；产品代码暂缓 |
| V54 | MINIAPP_SCHEMA | 小程序 BIM 源对象版本迁移档案；历史任务保持 NULL |
| V55 | M3Y-5A | 对象主存不变量与逻辑目录 |
| V56 | MAIN / COLLAB-BIM-V1A | Expand：兼容结构 |
| V57 | MAIN / COLLAB-BIM-V1A | Backfill：证据回填与角色 reconcile |
| V58 | MAIN / COLLAB-BIM-V1A | Constraints：隔离验收后收紧约束 |

V52-V54 自本门禁起视为已占用并随 main 保留迁移文件，但这不等于小程序产品候选已合入或可发布。M3Y-5A 工作区中的 `V52__m3y5a_object_primary_logical_directory.sql` 草稿必须重命名为 V55 后才允许提交。

## 共享文件 Owner

### MAIN_SHARED_INTEGRATOR

唯一负责以下共享热点：

- `backend/delivery-app/src/main/resources/db/migration/**`
- `backend/delivery-core/**` 的安全与账号共享契约
- `backend/delivery-data-steward/**` 的资产、StorageService 与对象版本共享能力
- `backend/delivery-visualization-adapter/**` 的 Viewer 与轻量化共享能力
- `packages/platform-contracts/**`
- 数据中台 `frontend/**` 中跨端共用的接口契约

### M3Y-5A_OWNER

可负责逻辑目录、对象主存规则及其专项测试；凡涉及上述共享热点，必须提交给 `MAIN_SHARED_INTEGRATOR` 统一整合。正式迁移只能是 V55。

### COLLAB_OWNER

可负责：

- `backend/delivery-collaboration/**`
- `collaboration-frontend/**`
- 协同专属脚本、规格与任务图

不得自行创建 V56-V58，不得直接修改 StorageService、Core Security、Visualization Adapter 或数据中台前端共享文件。

### MINIAPP_OWNER

可负责 `miniapp/**` 与 `backend/delivery-mobile/**` 的后续功能。对平台共享契约的修改同样必须交由 main 集成。

当前 `debc84d` 产品提交链不得同步到其他分支；修复历史 READY Viewer 兼容并重新验收前，只允许使用 main 已保留的 V52-V54 schema 基线。

## 协同分支同步规则

- 后续协同开发应从本门禁完成后的新 `main` 创建干净工作树，不再继续合并旧协同分支历史。
- 当前允许保留并重放的协同提交只有：`618c8cb`、`7c13ac5`、`ab69830`。
- 当前允许从 main 单独同步的共享提交只有本门禁的“迁移编号与 owner 冻结”提交。
- 小程序的宽提交不得直接 cherry-pick 到协同旧分支；新 main 当前只提供 V52-V54 schema 基线，不提供小程序产品能力。
- 未来 V56-V58 或共享 API 由 main 形成窄提交后，再逐项加入白名单。

## 验证边界

如执行运行验证，只允许：

- 统一候选端口 `18184`；
- fresh 隔离数据库或受控快照隔离库；
- 候选资源完成后全部清理。

严禁：

- 替换或停止正式 `8080`；
- 对正式数据库执行 Flyway、fixture 或治理写入；
- 修改正式静态站点、Nginx 或公网发布目录。
