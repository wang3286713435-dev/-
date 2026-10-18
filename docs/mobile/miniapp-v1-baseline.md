# 小程序 V1 实施基线与隔离证据

采集时间：2026-07-20（Asia/Shanghai）

## 代码基线

- 实施分支：`codex/miniapp-v1`
- 分支起点：当时本地已验收 `main` `33e1293bf4e3f19d1823582dd4826f6aa1a4dbde`
- 当前重基主线：`e753224f2661a34f49c3dc10129bd7e0b3e49902`，包含 M3Y-4 收口及 Viewer 同源资源修复。
- 方案固化提交：`fca63962c887958c9e1cacbe2f336ebb88b73c84`
- V1 技术候选基础提交：`322f01c8375e38e06454751eaa9f0806986362fd`；双域名配置提交：`708c549206758ddee6ae32657bd4bd58296d44e1`；上传/BIM/下载/CI 收口提交：`c42d29afae51add99b7b0c515df346927b076b15`；M3Y-4 迁移门禁提交：`36c99be071957a176c610e6a5f2227422585c408`；组合门禁修复提交：`1910242fec2f47e7f5f35ed37c6fdcc29d627572`。
- M3Y-4 已进入当前 `main`；小程序分支已两次重基并保留其 NAS 自动入队逻辑与 `e753224` 的 Viewer 同源静态资源路径。
- 迁移边界：V50 及以前不改；V51 由 M3Y-4 使用；小程序固定使用 V52（基础）、V53（上传硬化）、V54（BIM 源对象版本）。多分支集成门禁已冻结这三个编号，后续批次不得复用。
- 2026-07-21 多分支门禁结论：V52-V54 迁移档案进入 main 作为冻结 schema 基线；`debc84d` 产品代码因历史葛兰岱尔 READY 模型不可见回归暂缓合入。这不代表小程序能力已进入 main 或可发布。
- `scripts/dev/check-miniapp-migrations.sh` 对 PR 比较目标分支、对 `main` 推送比较上一个主线提交、对候选分支比较 `origin/main`；既保护主线已执行迁移，又允许未合并候选迁移在隔离环境中修正。

## 正式 8080 只读指纹与并发更新

本小程序任务从未停止、替换或调试正式进程，也未向正式数据库执行写入。启动时只读基线为：

- 监听端口：`8080`
- 进程 PID：`11085`
- JAR：`/Users/vc/.zhuoyu-delivery/deployments/delivery-app-glandar-viewer-lan-fix-6097aa82e1c5.jar`
- SHA-256：`6097aa82e1c5f0527e0778418896a5098fdc40cc8a34aeab11ea829d23dba0a7`
- 文件大小：`76328149` bytes
- 本地修改时间：`2026-07-18 12:19:17`
- 健康响应 SHA-256：`647a83cca85203d6d4eb07eea84ef6eb91d5c6482eaff2ac8bb65a342b9f2946`
- 正式 MySQL 容器：`58a0f2a8b9fa0ea3228df49158153a5502696ba0814b11bade75d779bd2e5b04`，启动时间 `2026-07-20T02:34:23.323777959Z`，状态 `running`。
- 正式数据库元数据快照 SHA-256：`85f650ccea440cab1b494b20f8dbe6feaee105cc7ebb28d113f6a5d4e0d0a9f9`；Flyway：`49|49|0`（SQL 成功数|最高版本|失败数）。

本轮候选验证进行期间，另一条正式主线流程于 `2026-07-20 18:49:02` 更新了 8080。收口时只读观察到：

- 新 PID：`99591`
- 新 JAR：`/Users/vc/.zhuoyu-delivery/deployments/delivery-app-unified-m3y4-e753224-530a54a426da.jar`
- 新 JAR SHA-256：`530a54a426da3c2adebdbacd71ea157402a5527d709e66670935a4ee93f17dc9`；大小 `76382606` bytes。
- 健康响应 SHA-256 仍为 `647a83cca85203d6d4eb07eea84ef6eb91d5c6482eaff2ac8bb65a342b9f2946`。
- 正式 MySQL 容器身份、启动时间、状态和镜像未变；数据库元数据快照变为 `eb498db716b8eb5252201c194c6958f9a612d17fc6dc96af9d2ee88d81722f1a`，Flyway 已为 `51|51|0`。
- 这次正式更新不属于小程序候选操作；小程序候选始终只使用 `18184`、`127.0.0.1:13326` 和专用容器。这里仅记录并发事实，不把正式 M3Y-4 部署等同于小程序 V1 验收。

## 候选环境约束

- 候选端口 `18184`，隔离 MySQL 仅绑定 `127.0.0.1:13326`；从未修改正式 `8080`。
- 隔离数据库：`delivery_int_be1_miniapp_rebase_20260720`（实库门禁）和 `delivery_int_be1_miniapp_candidate_20260720`（候选运行）；临时 MySQL 8.4 容器 ID 为 `c26a7db0d8815bd48191473fb022f1f3167f956585cf081550efdf3ead30188e`，带 `zhuoyu.scope=miniapp-v1-rebase` 专用标签。
- 实库升级门禁从空库依次停在 V51、V52，再插入历史文件/对象版本/上传/轻量化任务后升到 V54：1/1 通过；三阶段分别为 `51|51|0`、`52|52|0`、`54|54|0`。历史任务保持 `source_object_version_id=NULL`，不会猜测或伪造绑定。
- V53 MySQL 并发门禁 2/2 通过：相同幂等键只占一个批次槽位，外部写入晚到时能从 `DEAD` 回到可重试清理状态。两组测试夹具收口计数均为 0。
- Flyway 当前依赖对 MySQL 官方测试声明仅到 8.1；本轮已在 MySQL `8.4.x` 实跑通过，但依赖升级仍应作为独立工作，不借本候选扩大范围。
- 候选应用健康为 `UP`，实时 `/v3/api-docs` 与共享契约一致；30 条移动/Viewer 路由、32 组响应的存储实现字段扫描通过。
- 候选应用、升级测试和 V53 实库测试日志均通过数据库密钥精确比对及敏感模式扫描；运行时与直接 Flyway 测试均将 `org.flywaydb.core.FlywayExecutor` 提升到 `WARN`。
- 验证完成后已停止最终候选 PID `90607`、移除上述 `--rm` MySQL 容器并销毁其中的两个隔离数据库；`18184` 与 `13326` 均无遗留监听。
- 临时候选目录与日志已可恢复地移入 `/Users/vc/.Trash/zhuoyu-miniapp-v1-rebase-20260720.AaOViZ`；隔离 MySQL 容器内数据库不可恢复。
- 候选 MinIO 仍禁用，因此未执行真实对象写入、病毒扫描和跨端 10 秒业务验收。
- HTTPS 域名已具备并固定为父子业务映射：`datahub.zhuoyusmart.top` 承载项目管理平台与移动 API，`collab.zhuoyusmart.top` 承载项目内协同 Viewer；两者 HTTPS 连通和证书校验已通过。
- 业务验收时必须将上述域名路由到隔离候选环境，不得为验收而替换正式 `8080`；同时在微信后台分别配置 request/upload/download 合法域名与 `web-view` 业务域名。
- 正式运行配置必须显式设置 `SPRING_PROFILES_ACTIVE=production`；上传开关开启时，该配置档会强制要求 ClamAV 扫描模式和其他生产安全参数。
- 不将开发身份模拟器编译进生产包。
- M3Y-4 主线重基和迁移复核已完成；MINIAPP-1 仍因真实 MinIO/ClamAV、跨端同步和真机门禁未完成而保持候选状态。

## 微信开发者工具证据

- 已导入：`miniapp/dist/dev/mp-weixin`。
- 工具版本：Stable `2.01.2510280`，模拟器已真实渲染 `pages/auth/loading`。
- 当前使用 `touristappid`；页面正确显示“微信小程序身份服务尚未配置”。
- 控制台的身份交换 `503`、游客模式和本地 `18184` 域名提示源于开发联调配置，不代表生产 HTTPS 域名不可用。

## 候选门禁结果

- 后端全模块干净 Maven：469 条，失败 0、错误 0、跳过 5；其中 464 条实际执行通过。被跳过的 3 条本批实库用例已在上述隔离 MySQL 8.4 中另行以 1/1 和 2/2 实跑通过。
- 共享契约包：11/11，测试、类型检查、候选 OpenAPI 反向校验均通过。
- 数据中台 Web：16/16，生产构建通过。
- 协同 Web：155/155，生产构建通过。
- 微信小程序：69/69，TypeScript/Vue 类型检查和微信生产构建通过。
- 统一脚本结果：`MINIAPP_V1_TECHNICAL_CANDIDATE_CHECK_PASS`；该结果不等于正式上线。

## 仍需业务验收的硬门禁

- 最终企业 AppID 下的微信登录、手机号和 `web-view`；在微信后台配置 `datahub` 的 request/upload/download 合法域名与 `collab` 业务域名。
- 真实 MinIO + ClamAV 的照片/PDF 上传、隔离、转存、删除失败重试、`DEAD` 告警/管理员重放，以及 Web/手机 10 秒跨端可见。
- 真实 Web 轻量化引擎产生的 `READY` 模型；iPhone 和 Android 的旋转、缩放、构件选取、横竖屏和返回。
- HTTPS 网关访问日志对文件票据、Viewer 启动码/会话路径的脱敏验证。
