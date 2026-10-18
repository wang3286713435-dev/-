# DataHub 左侧 BIM 协同大厅入口设计

## 目标

DataHub 左侧全局菜单“BIM 协同”点击后，在当前标签页打开 `https://collab.zhuoyusmart.top` 的协同大厅。

## 入口边界

- 左侧全局入口不绑定项目，不签发项目 launch ticket，不检查 READY 模型。
- 已存在 Collab 大厅会话时直接进入项目大厅；没有会话时由 Collab 展示自己的登录页。
- 项目列表、项目卡片中的“项目协同”继续使用项目锁定的一次性 launch ticket，进入对应项目工作区。
- 既有 `/bim-collaboration` 路由和旧链接继续保留，避免书签或历史链接白屏；本批只改变左侧菜单点击行为。

## 实现

- 复用 `VITE_COLLABORATION_ORIGIN`，默认值为 `https://collab.zhuoyusmart.top`。
- 菜单点击通过 `window.location.assign` 在当前标签页跳转，不使用新窗口。
- 对目标地址执行既有 Collab origin 校验，不允许配置成非预期域名。
- 不修改后端、Flyway、数据库、权限规则、Collab 静态包或对象化 Worker。

## 验收

- 点击左侧“BIM 协同”后进入 Collab 大厅域名，不进入 DataHub 内部 BIM 页面。
- 不请求 `/api/core/projects/{projectId}/collaboration-launch-tickets`。
- 项目卡片的一次性项目跳转保持不变。
- DataHub 前端测试、类型检查和生产构建通过。
- 正式发布仅原子替换 DataHub 静态包，并保留旧静态包及回滚脚本。
