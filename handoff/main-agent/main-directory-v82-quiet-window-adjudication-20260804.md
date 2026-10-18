# MAIN-DIRECTORY V82 静默窗口裁决与 BIM-LW 所有权

日期：2026-08-04

## 本次正式运行态结论

- 正式 `8080` 未停止，PID `42046`、JAR SHA-256 `8fa2f417ed3ced47865d4c4781723390de14fd603c2b55caf7054ca29cc73990`、健康状态 `UP`、Flyway `V81` 全程不变。
- Autopilot 在当前 NAS 巡检自然结束、活动扫描归零后，由正式超级管理员 API 从 `RUNNING` 暂停为 `PAUSED`；窗口提前结束后已恢复为配置状态 `RUNNING`。
- 暂停期间没有活动扫描或活动对象化任务，未执行 V82 迁移、未发布 V82 候选、未开启 BIM-LW Worker/Retry。
- 5001 技术门禁通过，但正式审计指纹发生一次漂移，因此完整门禁按 fail-closed 规则停止，100000 未启动，V82 仍为 `NO-GO / NOT_RELEASED`。

## 审计漂移只读归因

失败窗口为北京时间 `2026-08-04 11:29:13–11:32:38`。正式库只读分组结果只有一条新增审计：

| 模块 | 动作 | 目标类型 | 数量 | 时间（北京时间） | 结果 |
| --- | --- | --- | ---: | --- | --- |
| mobile | mobile.security.refresh | MOBILE_AUTH_ATTEMPT | 1 | 11:32:11 | SUCCESS |

该记录没有项目、业务资源或操作人绑定；`details_json` 只有 `outcome` 字段。业务聚合、Flyway、授权、JAR、PID 和健康指纹均未变化。结论：漂移来自正式移动会话正常续期，不是 V82 候选、Autopilot 暂停或只读指纹工具写入。

## 后续 V82 门禁裁决

不得关闭或绕过正式审计写入。下一次 V82 正式旁路验证采用“业务零漂移 + 审计增量严格归因”门禁：

1. `businessSha256`、Flyway、授权、正式 PID/JAR/health 必须逐字节一致，任一漂移立即失败。
2. 记录门禁前 `core_audit_logs.max(id)`，门禁后只检查新增区间；不得用全表审计 SHA 的单一变化直接混淆候选写入与正常在线会话。
3. 审计增量只允许预先声明的 `mobile.security.refresh / MOBILE_AUTH_ATTEMPT / SUCCESS`，且必须无项目、业务目标和操作人绑定，详情键集合只能为 `outcome`。
4. 任意其他动作、字段、目标绑定或异常结果均立即失败；允许项也必须逐条计数、留时间窗口和脱敏来源证据。
5. 候选仍只能连接隔离数据库；正式库连接必须保持 SELECT-only。以上白名单不构成对业务哨兵或正式数据写入的忽略。

这样既不牺牲真实员工登录和审计完整性，也能证明隔离 V82 候选没有写入正式业务数据。门禁脚本按此规则完成并重跑 5001 与 100000 前，V82 不得发布。

## BIM-LW 唯一所有权声明

V82 目录映射正式完成后，BIM 轻量化共享模块由 main 独占负责开发、集成、迁移和发布，包括：

- 共享 BIM-LW 契约、权限、对象只读/优先级端口及正式 API；
- job、attempt、artifact set、8 个业务槽位、manifest、READY 指针、构件投影和发布台账；
- 转换引擎编排、Worker、Retry、rollout/admission、回退、完整性校验与正式灰度；
- 缩略图、预览图、Viewer 票据和公开分享所需的统一安全绑定。

DataHub、Collaboration 与微信小程序只消费 main 提供的共享契约、受控 Viewer/票据和只读状态，不得另建轻量化 Worker、Retry、账本、对象绑定或引擎编排。任何正式启用仍需在 V82 发布后另行通过隔离 E2E、灰度和用户批准；当前所有 BIM-LW Worker/Retry/批量入队/READY 正式绑定继续关闭。
