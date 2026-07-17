# INT-BE-1：数据中台与项目协同统一后端基线

更新时间：2026-07-17

状态：`隔离候选与正式 rollout 均已收口；统一 JAR 已运行在正式 8080`

## 目标

从当前 main 数据中台后端与已验收 collaboration G1 后端中，形成一个统一 JAR。统一候选必须同时提供 M3Y/对象存储/file-access/BIM 能力与协同登录/项目隔离/Viewer 安全能力。

INT-BE-1 开发与验收阶段只在 18184 验证；经用户单独批准后，INT-BE-R1 已完成正式 8080 切换。

## 来源

- main 基线：`0c17b40`
- collaboration 来源分支：`codex/collaboration-g0-real-poc`
- 来源 HEAD：`2d2aab4b19cca80ef18f2b960b5e7882fa890419`
- Web G1 核心：`829fd93`
- 模型输出安全修复：`67c3fbb`

## 整合原则

1. 只取已跟踪后端代码和测试。
2. collaboration 模块可整体纳入；共享模块必须三方合并。
3. main 的 V34/V46/V48 和可重复构建配置为最终基线。
4. 两套前端、文档、infra 和部署记录不进入本批。
5. 正式 8080 在开发和验收全过程保持不变。

## 隔离运行基线

- 正式 `8080` 当前 PID：`45816`。
- 正式运行包：`/Users/vc/.zhuoyu-delivery/deployments/delivery-app-collaboration-web-g1-065f6bd2e3f3.jar`。
- 候选仅监听 `18184`，使用独立 PID、日志和运行目录。
- 候选必须连接独立 MySQL schema，不得连接或写入正式共享 schema。
- 隔离 schema 可从正式库做一次性、同机受控克隆，以便验证真实项目权限和协同契约；克隆后所有测试写入只发生在隔离 schema。
- 候选数据库账号应只拥有隔离 schema 权限。测试完成后清理账号与 schema，或在报告中明确保留原因和清理命令。
- NAS、MinIO 和葛兰岱尔只允许作为只读外部资源参与候选验证，不得创建、移动、删除或覆盖真实文件和对象。

## 完成定义

- 统一 JAR在 18184 健康运行。
- 数据中台和协同安全核心矩阵同时通过。
- 干净空库迁移与隔离克隆库 validate 通过；正式共享库无写入、无迁移变化。
- 正式 8080 前后 PID/JAR/SHA 不变。
- 输出唯一统一 JAR 的绝对路径、SHA-256、源码提交和构建时间。
- 无 P0/P1 后，才能另开正式后端切换批次。

## 收口记录

- 2026-07-17：统一后端候选在 `18184` 完成验收，INT-BE-1 专项 `PASS=34 FAIL=0`。
- F1 已关闭旧回归脚本误连正式 schema 的风险，负向门禁 `PASS=23 FAIL=0`。
- M3G-8 `7/0`、file-access `18/0`、后端 210 项单元测试通过。
- 项目 518 的 M3Y-2A 结果为 `52/2`，仅剩允许的完整扫描门禁未就绪；未创建治理 batch。
- 候选进程、schema、账号和状态文件已清理，正式 `8080` 与共享数据库未发生变化。
- 本记录仅代表统一候选可以进入 `main`，不代表已经替换正式运行包。

## 正式发布记录

- 2026-07-17：用户批准 `INT-BE-R1`，统一后端由 `main@f38a255` 生成并正式切换到 `8080`。
- 正式 JAR：`/Users/vc/.zhuoyu-delivery/deployments/delivery-app-unified-int-be-r1-f38a255-2d48c331526c.jar`。
- JAR SHA-256：`2d48c331526c8786d5d473d7ad207e0e3cc0203410b16e372e06f7324b15f6c7`，与隔离候选完全一致。
- 两次 clean build 的全部模块 JAR 哈希一致，发布包具备可重复构建证据。
- Flyway 保持 `V48`，本次未推进正式数据库迁移。
- 数据中台对象优先读取 `7/0`、file-access `18/0`；协同登录、项目锁定、跨项目拒绝、Viewer Range、伪票据拒绝和 logout 失效均通过正式 HTTPS 冒烟。
- 回滚材料位于 `/Users/vc/.zhuoyu-delivery/backups/int-be-r1-20260717-105514`，包含旧 JAR、旧 launchd 配置、Schema/Flyway 备份与运行基线。
- 详细证据：`handoff/main-agent/int-be-r1-formal-rollout-report.md`。
