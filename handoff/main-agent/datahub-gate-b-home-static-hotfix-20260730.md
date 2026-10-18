# DataHub Gate B HOME 静态热修报告

## 结论

状态：`RELEASED_HOTFIX`

公网 DataHub 项目入口已经从旧版 `target:"BIM"` 修复为 `target:"HOME"`。员工从项目管理进入协同平台时，会打开同一项目的 `/p/{projectId}/overview`，不再因为项目没有 READY 模型而被 Viewer 门禁拦截。

## 发布边界

- 产品源码：`454e9d8697061c866cd58144073d9d0fc803cc3e`
- 构建时 main：`30e5b02c5e7fb1edeb3506809b40f3b018c02711`
- 仅替换 `datahub.zhuoyusmart.top` 静态包
- 未修改或重启正式 `8080`
- 未修改数据库、Flyway、MinIO、队列、Collaboration 静态包或功能开关
- 两份 `handoff/test-agent` 并行修改保持原样且未纳入提交

## 前后证据

- 旧项目卡片分包：`AssetCatalogPage-DPUt_pmP.js`
- 旧分包 SHA-256：`08e7cabb1c08f529b7c35dfc56415689412b6a984837fa9853996bea5dbf0d9c`
- 旧行为：唯一 `target:"BIM"`
- 新项目卡片分包：`AssetCatalogPage-DndTQLt_.js`
- 新分包 SHA-256：`5e82fa87c30af0ec004af85ab28507e8c1abac20dbee1f2c2a9961699eaff033`
- 新行为：唯一 `target:"HOME"`，无 `target:"BIM"`

## 测试与验收

- Gate A/B 入口专项：`10/10`
- DataHub 全前端测试：`54/54`
- TypeScript 检查与生产构建：通过
- 公网首页、JavaScript、CSS：HTTP `200`
- 匿名签发 HOME 票据：HTTP `401`
- 受控 canary：DataHub 登录、项目 503 切换、HOME 票据、Collaboration 兑换、项目上下文和 `/p/503/overview` 均通过
- 临时 Collaboration 会话已退出；DataHub 临时令牌最终不可继续使用
- DataHub Nginx 切换后未发现 5xx

## 正式运行态未漂移

- PID：`23081`
- JAR SHA-256：`98fe4aef9f4f9065baa028e2a22c547efa34c822a36c4dbeb3b48c42f2933620`
- 健康状态：`UP`
- Flyway：`V76`，`73` 条成功、`0` 失败
- Autopilot：`RUNNING`，最近结果 `NO_EXECUTABLE_CANDIDATE`
- Collaboration 前端 JavaScript SHA-256 仍为 `a700f369ea4fa62430dbc8b7f487b2119187a195a6fff5a69a5839df1eaf590e`

## 备份与回滚

- 本地发布记录：`/Users/vc/.zhuoyu-delivery/releases/datahub-gate-b-home-hotfix-20260730-113110`
- 云端新静态目录：`/opt/zhuoyu-datahub/releases/gate-b-home-454e9d86-5f9245c5-20260730`
- 云端完整旧包备份：`/opt/zhuoyu-backups/datahub-gate-b-home-hotfix-20260730-113110/static.before`
- 一键回滚：`/opt/zhuoyu-backups/datahub-gate-b-home-hotfix-20260730-113110/rollback-datahub-static.sh`
