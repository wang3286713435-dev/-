# DataHub 与协同平台 Gate A 隔离候选验收

记录时间：2026-07-28（Asia/Shanghai）

状态：`GATE_A_CANDIDATE_PASS / NOT_RELEASED`

## 1. 实现结论

- DataHub 与 Collab 共用同一个公司员工账号、Web session、`authVersion` 与项目权限事实源。
- DataHub 项目卡片已按项目去重，多角色不再生成重复项目卡。
- `canEnterCollaboration` 由服务端实时计算；无权时 DataHub 不显示入口，手工请求启动票据仍由后端返回 403。
- 跨项目访问保持隐藏语义，启动票据只能消费一次。
- V75 只为有效内部项目角色授予 `COLLAB:ENTER:PROJECT` 与 `TEAM:VIEW:PROJECT`，不授予管理或审计权限。
- Viewer、BIM-LW Worker/Retry、外部成员、对象化 Worker 在候选运行时仍为关闭状态。

## 2. 自动化证据

- 后端 Maven reactor：`BUILD SUCCESS`，失败 0。
- DataHub Web：54/54，类型检查与生产构建通过。
- Collab Web：284/284，类型检查与生产构建通过。
- 共享契约：7/7 通过。
- MySQL 8.4：V75 fresh/幂等专项通过；固定隔离库由 V74 追加升级到 V75。

## 3. `18184` 运行态证据

最终 Gate A JAR SHA-256：

`bdd57ec1563ec162940914a737d90977c7e0e51615e9844c206ca3b8075884fa`

隔离候选实际通过：

- 管理员只返回 2 张唯一项目卡，两项均可进入协同。
- DataHub 启动票据兑换 Collab 成功，项目大厅返回 2 个有权项目。
- 同一启动票据第二次兑换返回 401。
- 工程师只能看到项目 1；DataHub 对项目 2 启动请求返回 404，Collab 进入项目 2 返回 401。
- 在隔离库临时撤掉工程师 `COLLAB:ENTER:PROJECT` 后，DataHub 能力位立即变为 `false`，启动请求返回 403；恢复权限后重新可用。
- 候选健康状态为 `UP`。

## 4. 正式环境边界

本批没有停止或替换正式 `8080`，没有修改正式数据库或 MinIO。收口时只读指纹：

- 正式 `8080`：PID `70033`，健康状态 `UP`。
- 正式 JAR：`delivery-app-object-file-ops-v61-d46bb5f8-76b4471b.jar`。
- 正式 JAR SHA-256：`76b4471bbc91b7e15b0f849444ba9606d40deebe286cc9716ae685005297d85a`。
- 正式 Flyway：`61 | 61 | 0`。

正式进程与开工基线不同，是其他主线任务已更新的 V61 JAR；本分支始终只使用 `18184 + 13326`。

## 5. 下一门禁

Gate A 已通过，可进入 Gate B。Gate B 需独立完成项目讨论、一对一、`@`、已读/未读、幂等、限流、正文脱敏和项目/参与者隔离。Gate B 未通过前不开放 Gate C 资源卡片。
