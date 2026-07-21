# 卓羽项目协同 BIM-V1A Loop A 候选自测

日期：2026-07-21

开发基线：`main@65be324ce2a6de49459cec1d1bd85d55c53df2b3`

分支：`codex/collaboration-bim-v1a-loopb`

候选状态：`COLLAB_ONLY_CANDIDATE`

正式发布：`NOT_STARTED`

## 1. 本次候选范围

- 自定义角色不能创建、更新或分配五项项目负责人专属动作。
- `ProjectOwnerActionGuard` 对负责人专属业务重新读取 ACTIVE 成员，核对成员绑定与权限版本，并同时核对协同 `PROJECT_OWNER` 和 Core `PROJECT_ADMIN`。
- 工程树 port/service/controller 候选：工作区门禁、节点项目归属、ACTIVE/未删除/非 ROOT 过滤、嵌套树。
- 协同前端工程树 API 与 DTO 契约。
- 自定义角色编辑器隐藏 BUSINESS 负责人专属权限；后端仍是最终防线。
- 任务图、规格、计划和权限审计结果同步到 `main@65be324` 门禁之后的现状。

## 2. TDD 红灯证据

1. 五项保护权限测试在旧实现下无法返回专用拒绝码，共 7 项失败。
2. `ProjectOwnerActionGuard` 测试先因生产类不存在而编译失败。
3. 工程树 service/gateway/controller 测试分别先经历缺类编译失败和嵌套树断言失败。
4. 隐藏 ROOT 后顶层 `parentId` 规范为 `null` 的测试先失败，原候选会返回不可见 ROOT 的悬空 ID。
5. 前端自定义角色目录禁止 BUSINESS 的测试在旧实现下 2 项失败。
6. 前端工程树 API 测试先因生产模块不存在失败。

## 3. 最终自测

### 后端

```text
cd backend
./mvnw -pl delivery-collaboration -am test
```

结果：`BUILD SUCCESS`；`delivery-collaboration` 共 `292` 项测试；`-am` 实际受测模块合计 `337` 项测试，`0` 失败，`0` 错误，`2` 项既有环境条件跳过。

新候选关键测试：

- 自定义角色保护权限：7 项。
- `ProjectOwnerActionGuard`：6 项。
- 工程树 service/controller/条件装配：6 项。
- `WorkspaceAccessService`：既有 11 项继续通过。

### 前端

```text
cd collaboration-frontend
pnpm test
pnpm build
```

结果：`180/180 PASS`；`vue-tsc --noEmit` 通过；Vite 生产构建通过。

### 静态检查

- `git diff --check`：PASS。
- YAML 解析：PASS。
- 修改路径仅在 `backend/delivery-collaboration/**`、`collaboration-frontend/**` 和本批允许的文档/任务图中。

## 4. 明确未完成

- 没有生成或执行 V56-V58。
- 没有修改 V55、StorageService、Viewer、Core Security、项目管理平台 `frontend/**` 或共享正式数据库。
- 没有实现 `MasterDataEngineeringTreeGateway`。在 main 提供 Gateway Bean 前，工程树候选路由条件关闭。
- 没有补 Core 精确路由白名单，没有进行真实工程树 HTTP 联调。
- 没有冻结 BigDecimal wire 格式、经营专用 DTO 或携带最新数据的 409 错误包。
- 没有在 `18081/18184` 启动新候选，没有发布、没有切换正式 `8080`。

## 5. 下一门禁

1. main 先提交并验证 M3Y-5A/V55。
2. main 基于真实 V55 结构冻结 Java DTO、BigDecimal、409 data、MasterData gateway 和 V56-V58 窄提交。
3. 协同分支只同步 main 列入白名单的窄提交，再接真实文件、模型、经营和工程树。
4. 完成 `18081` 隔离联调后，再交 main 做 `18184` 统一 JAR 双端回归。
