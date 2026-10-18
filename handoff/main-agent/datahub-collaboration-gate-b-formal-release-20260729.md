# DataHub / Collaboration Gate B 正式发布报告

## 结论

状态：`RELEASED`

- 统一后端与 Collaboration Gate B 前端已受控发布。
- DataHub 静态前端未替换。
- 正式数据库由 Flyway `V61` 连续升级至 `V76`，无失败记录。
- Asset Worker、对象化 Worker、通知调度已恢复；Viewer、BIM-LW Worker/Retry 与 Gate C 仍保持关闭。

## 发布基线

- Main SHA：`454e9d8697061c866cd58144073d9d0fc803cc3e`
- Gate B 集成提交：`a2e72396dffee1ee81ad39bee951044391e313b2`
- 历史目录投影映射提交：`454e9d8697061c866cd58144073d9d0fc803cc3e`
- 正式统一 JAR SHA-256：`98fe4aef9f4f9065baa028e2a22c547efa34c822a36c4dbeb3b48c42f2933620`
- 正式 PID：`23081`
- 健康状态：`UP`
- Flyway：`76 | success=73 | failure=0`

## 验证结果

- 后端：`1178` 项测试通过，`0` failure/error，`36` 条条件跳过。
- Collaboration 前端：`346/346`，生产构建通过。
- DataHub 前端：`54` 项测试与生产构建通过；保留既有 Vite chunk warning。
- 共享契约：`26/26`，生成契约和 TypeScript 检查通过。
- Gate B 隔离专项：`PASS=15 FAIL=0`。
- 30 分钟负载：`PASS=13 FAIL=0`，60,000 次增量读取、20 次发送、无 5xx、无重复或丢失。
- 正式小范围灰度：DataHub、Collaboration 项目讨论、一对一、@、未读/已读、撤权、跨项目拒绝和审计正反路径通过。
- 移动端回归：登录、项目锁定、统一文件根目录、移动上传、幂等、同账可见与 Range `206` 通过。
- 历史目录投影：17 个可访问项目根目录均非空；项目 508=`3`、516=`5`、505=`47`；分页、opaque 句柄与跨项目关闭失败通过。

## 正式运行态

- Autopilot：`RUNNING`，最近结果为 `NO_EXECUTABLE_CANDIDATE`。
- 对象化活动 lease：`0`。
- Asset Worker：开启。
- 对象化 Worker：开启。
- 通知调度：开启。
- Viewer：关闭。
- BIM-LW Worker/Retry：关闭。
- Gate C：关闭。

## 公网静态发布

- URL：`https://collab.zhuoyusmart.top`
- 云端 release：`/opt/zhuoyu-collab/releases/gate-b-v76-454e9d86-1ee5253092ab`
- `index.html` SHA-256：`1ee5253092ab5a5f7f21d9db62bb0f593106fead90c8ccfee302c755edd40ab2`
- JavaScript SHA-256：`a700f369ea4fa62430dbc8b7f487b2119187a195a6fff5a69a5839df1eaf590e`
- CSS SHA-256：`4a11a969ca95799f454e7b414ef86c99065f68197da872082c0b0d60ba0e3423`
- 公网首页、JavaScript 与 API 拒绝边界通过；切换后 Nginx 无 5xx。

## 备份与回滚

- 发布包：`/Users/vc/.zhuoyu-delivery/releases/gate-b-v76-20260729-143118`
- 数据库备份：`backup/delivery-platform-v61.sql.gz`
- 数据库备份 SHA-256：`89499f88daa4d4741f191c32a31eaf7d0eb1f7cde19f8d23739e29db26248cba`
- 后端回滚入口：`rollback.sh`
- Collaboration 静态回滚入口：`rollback-collab-static.sh`
- 云端静态回滚包：`/opt/zhuoyu-backups/gate-b-v76-static-20260729-1702`

## 过程说明

隔离全库克隆阶段曾耗尽 Docker 虚拟磁盘并使正式 MySQL 短时退出。正式迁移前已仅清理可重建构建产物和失败隔离容器/匿名卷，恢复约 29 GiB 可用空间；随后重新核对正式数据库、后端、队列与依赖，确认无数据、迁移或队列漂移后才继续发布。正式切换后的当前 JAR未再出现旧失败包的 Logback 类缺失问题。

本次不代表 Gate C、Viewer 或 BIM-LW 已发布，也不扩大 `COLLAB_AUDIT:VIEW:PROJECT` 默认角色权限。
