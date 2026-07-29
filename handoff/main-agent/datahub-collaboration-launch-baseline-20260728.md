# DataHub 与协同平台真实绑定开工基线

记录时间：2026-07-28（Asia/Shanghai）

状态：`BASE-0_PASS / IMPLEMENTATION_STARTED`

## 1. 代码基线

- 开工主线：`01478cbaddee3506d5607e2d69002ac7e00b970e`
- 实施分支：`codex/datahub-collaboration-launch`
- 规格与计划回放后起点：`9bf311ed`
- 集成基线最高 Flyway：`V72__lightweight_model_public_share.sql`
- 本批迁移：V73（统一 Web 会话）、V74（工作区唯一性）、V75（Gate A 角色权限）、V76（Gate B 消息台账）。

规划工作树中的 PoC、旧规格、测试报告和其他未跟踪文件没有进入本分支。

## 2. 正式环境只读指纹

- 正式端口：`8080`
- 健康状态：`UP`
- 启动时 PID：`83328`
- 运行 JAR：`delivery-app-mobile-device-v61-6be5d053-4ef5263f.jar`
- JAR SHA-256：`4ef5263f9feb82d0c3ce4fff0cfa9455103c7bbf46628bf10ddbc5abf2b2bb45`
- 正式数据库 Flyway：`61 | 61 | 0`（记录数 | 最高版本 | 失败数）

本批候选阶段不停止或替换正式 8080，不修改正式数据库、正式 MinIO 或公网网关。由于正式数据库仍为 V61，迁移验收必须至少覆盖 fresh、正式 V61 结构/数据快照和最新主线 V72 三条升级链。

## 3. 隔离资源

- `18184`：开工时无监听，可供统一候选使用。
- `13326`：开工时无监听，可供一次性 MySQL 8.4 隔离验证使用。
- 隔离数据库前缀：`delivery_platform_collab_launch_`
- 不终止其他任务后来占用的 18184/13326；真正启动前再次检查端口和进程归属。

## 4. 开工前自动化基线

### 后端

- Maven reactor：`BUILD SUCCESS`
- 测试总数：875
- 实际通过：853
- 失败：0
- 错误：0
- 环境条件跳过：22

### 共享契约

- 测试：7/7
- TypeScript 类型检查：通过

### DataHub Web

- TypeScript/Vue 类型检查：通过
- 生产构建：通过
- 当前尚无 test 脚本；Gate A 接线前必须补最小 Node/TypeScript 行为测试入口。

### Collab Web

- 测试：263/263
- TypeScript/Vue 类型检查：通过
- 生产构建：通过

新工作树首次运行前端检查时仅因缺少 `node_modules` 报 `tsx/vue-tsc command not found`；随后按各目录锁文件执行 `pnpm install --frozen-lockfile`，未修改依赖版本或 lockfile，完整重跑通过。

## 5. Gate A 开工边界

先实现并验证：

1. 统一 Web 会话台账和旧协同会话升级失效。
2. DataHub JWT 绑定 `sid + core_users.auth_version`。
3. DataHub、Collab、移动端的统一撤销。
4. Collab 启动票据、账号级 Cookie、多项目工作区和多 nonce CSRF。
5. DataHub 项目权限唯一权威和服务端功能闸门。
6. 协同审计与两个 Web 前端接线。

Gate A 全绿前不创建 Gate B 消息表，不开放 Gate C 资源引用，也不启用 Viewer、BIM-LW Worker、Retry 或外部成员。
