# 协同入口权限拒绝被消息功能开关覆盖：窄修复

基线：M `9c5ec0a4`。独立工作树 `collab-entry-denial-20261105`。

## 真实触发与原因

metadata_resume 的完整 JAR + HTTP 隔离验收 L 中，项目 3 为新导入且初始化完成的活动项目。普通员工未加入项目：DataHub 文件入口返回 403，而使用真实 Cookie/CSRF 的 `POST /api/collaboration/projects/3:enter` 返回 404 `FEATURE_DISABLED`（消息未开放）。原始证据位于：

`/Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102/full-bootstrap-20261105-l/last-browser-error.json`

默认 `enterBoundProject` 允许归档消息回退。它捕获活动项目进入失败后，无条件先检查消息开关；因此普通项目权限拒绝被覆盖。即使不走该回退，外层 catch 也会把中央授权拒绝包装成 401 会话无效。

## 修改边界

只修改 `CollaborationApplicationService.enterBoundProjectInternal` 及对应回归测试：

- simple 模式仍先运行既有成员 reconciliation，保证移出成员的旧 workspace 得到撤销。
- 活动进入失败时重新调用中央 `COLLAB:ENTER:PROJECT` 授权，原样保留中央 403 拒绝与业务码。
- simple 模式传给最终事务的归档回退参数为 false；准备和最终锁定检查之间发生撤权时也重新取得中央拒绝，避免回到消息开关。
- 非权限失败保留原会话处理；旧模式归档消息回退及消息开关语义不变。
- 不改变消息功能开关，不扩大项目成员范围，不修改 SQL、数据库、前端或正式服务。

## 红绿验证

命令：

```sh
JAVA_HOME=/Users/vc/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
  ./backend/mvnw -o -f backend/pom.xml -pl delivery-collaboration -am \
  -Dtest=CollaborationApplicationServiceTest -Dsurefire.failIfNoSpecifiedTests=false test
```

红测：77 项中 6 项失败，覆盖默认/显式消息路径/原子进入三种入口，以及消息开关两种状态。实际失败为中央拒绝被 FEATURE_DISABLED 或 SESSION_INVALID 覆盖。

新增回归还覆盖检查期间撤权、消息关闭时正常成员仍可进入。整类既有测试包含旧模式归档回退、消息开关、会话过期、账号停用、原子进入和 ticket/workspace 行为。

证据目录：`/Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102/collab-entry-denial-20261105/`，保存 red.log/red.xml 和最终绿测日志/XML。测试使用 H2 临时会话表和受控授权 mock 定位错误分支；它不是新的完整 HTTP 或真实员工浏览器验收。metadata_resume 的下一轮完整 HTTP 将使用本提交验证实际 403 业务码。

最终结果：`green-02.log` / `green.xml`，**78/78 通过，BUILD SUCCESS**。无外部容器、无真实存储调用、无正式数据修改；本任务验证进程已自然结束。
