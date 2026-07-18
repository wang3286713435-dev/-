# HO-1 统一 JAR 隔离合包验证报告

- 执行日期：2026-07-18
- 执行分支：`codex/ho1-unified-candidate`
- main 基线：`1f867f9`
- 结论：**HO-1 隔离候选通过，可进入代码合并评审；未发布，不代表正式 8080 已切换。**

## 1. 合入范围

| 内容 | 来源 | HO-1 提交 |
| --- | --- | --- |
| WEB-G1C 协同后端 | `cff17498d5973a6d195e2d9022c6a87aed377520` | `ce96291` |
| WEB-G1C 协同前端与官方 Logo | `52cfbd0c95b805931fad6cb40bd1f4623c9c7204` | `ead5429` |
| 任务图、规格、计划和 QA 证据 | 协同交接文件 | `71a2a4a` |

Logo 提交只进入 `collaboration-frontend/**`。构建检查确认协同前端静态文件没有打入统一后端 JAR。

## 2. 构建产物

| 产物 | SHA-256 |
| --- | --- |
| 统一后端 JAR | `0990ded76e789d50334a46594993f02bb483d2d3f8a7ae0ec9a04aa65b21abd3` |
| 数据中台前端 dist | `7c2ea37f7cda3304345d82da7946568bf52f3b7176283c0c4bd1610b9075944a` |
| 协同前端 dist | `12f0ffb9cc741d9318a4a50987bb83d0cd3ce59478d65b60f73dcb61bd8661af` |

统一 JAR 同时包含数据中台模块、`delivery-collaboration` 和当前 V49 迁移。

## 3. 隔离验证结果

### 空库 fresh migrate

执行 `scripts/dev/check-ho1-unified-candidate.sh`：

- `PASS=13 FAIL=0`
- 使用临时空库和受限数据库账号。
- 统一 JAR 仅在 `18184` 启动。
- Flyway 显式启用，空库完整迁移到 `49:49:0`。
- 协同表和 M3Y-2B V49 执行台账均存在。
- 数据中台与 WEB-G1C 团队 OpenAPI 路径同时存在。
- 结束后临时库、账号、进程和文件全部清理。

### 正式库快照 snapshot validate

执行 `scripts/dev/check-int-be1-unified-backend.sh run`：

- `PASS=34 FAIL=0`
- 从正式 V48 结构和受控业务快照创建另一隔离 schema。
- 候选启动后由统一 JAR 将隔离快照迁移到 V49。
- 数据中台登录、项目切换、对象化文件 Range 读取通过。
- 协同登录、项目大厅、项目锁定、跨项目拒绝、Viewer 票据、Range 206、退出失效通过。

### WEB-G1C 与数据中台回归

- WEB-G1C 团队只读黑盒：`PASS=15 FAIL=0`
  - 当前项目成员、角色、单位、外部邀请可读。
  - 503 workspace 读取 504 团队被拒绝。
  - 响应禁出字段扫描通过。
- M3Y-2B：`PASS=52 FAIL=0`
- M3G-8 对象优先读取：`PASS=7 FAIL=0`
- file-access：`PASS=18 FAIL=0`
- 后端测试汇总：`297 tests / 0 failures / 0 errors / 2 skipped`
- 协同前端：`142/142`
- 数据中台前端和协同前端生产构建均通过。
- `18184` 连续五次健康检查均为 `UP`。

## 4. 正式环境保护结果

HO-1 前后均确认：

- 正式端口：`8080`
- 正式 PID：`11742`
- 正式 JAR：`/Users/vc/.zhuoyu-delivery/deployments/delivery-app-unified-int-be-r1-f38a255-2d48c331526c.jar`
- 正式 JAR SHA-256：`2d48c331526c8786d5d473d7ad207e0e3cc0203410b16e372e06f7324b15f6c7`
- 正式 Flyway：`48:48:0`
- 正式 PID、JAR、SHA、Flyway 和关键业务计数均未变化。
- 项目 518 未新增治理 batch。
- `18184`、隔离 schema、受限账号和候选状态文件已全部清理。

## 5. 裁决

HO-1 已满足任务图中的统一 JAR、空库迁移、快照验证和双端回归要求。当前分支具备进入 main 代码合并评审的条件。

当前**不具备直接宣称正式发布完成**的条件，因为本轮按要求没有：

1. 替换或重启正式 `8080`。
2. 修改正式数据库。
3. 发布两套新静态包。
4. 在 HTTPS 候选入口做发布前 Viewer Cookie 和双端浏览器复核。

正式切换应另开发布门禁：备份当前 JAR/静态包，部署候选，完成 HTTPS 浏览器验收，再决定是否保留或回滚。
