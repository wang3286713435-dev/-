# M3Y-4：巡检自动入队与全项目收口实施计划

更新时间：2026-07-20

状态：`产品能力已收口；V51 已于 2026-07-20 正式发布；全项目 Autopilot 已启动并开始生成后台对象化任务`

收口证据：M3Y-4/F1 专项 `PASS=30 FAIL=0`，P0/P1 为 0；巡检公平轮转、完整成功扫描证据门禁、串行项目调度、失败隔离、幂等、权限与禁出字段均已通过隔离候选验证。正式 rollout 后已观察到巡检证据落库、自动 job 创建和 worker 持续处理；全量进度仍以实时状态机为准。

## 一、批次定位

M3Y-4 承接 M3Y-3 的失败池、续批和熔断能力，目标是让平台可以在后台持续把“当前可读、仍为 NAS_ONLY 的有效文件”自动加入对象化队列，并按项目顺序推进，直到全项目只剩：

- 已对象化文件；
- 经 M3Y 治理确认的历史失联/歧义/不可读项；
- 需要人工处理的失败池项。

本批不是 M3Y-5，不切换对象主存，不做 multipart 上传会话，不改逻辑目录模型，也不退役 NAS 原目录。

## 二、核心原则

1. 巡检只产生事实：文件当前是否可见、可读、大小和 mtime 是否稳定。
2. 自动入队只接管当前可读的有效台账，不处理 `SOURCE_UNREADABLE`、`SOURCE_MISSING_CONFIRMED`、歧义治理项或已软退役记录。
3. 已有 active object version 的文件不重复上传。
4. 新发现文件和重新出现文件进入对象化候选，但必须受项目权限、对象存储健康、批大小、容量上限和失败池规则约束。
5. 全项目推进按项目串行或低并发执行，不能一次性把所有项目、所有文件塞进队列。
6. 正式 8080 和正式数据库不在开发/验收阶段被修改；真实全项目执行另走 rollout 批次。

## 三、推荐方案

采用“巡检后标记候选 + 自动调度器按项目创建连续队列”的方案。

### 1. 自动候选规则

文件必须同时满足：

- `data_file_resources.deleted = 0`；
- 项目未归档、用户可见、平台允许治理；
- 来源状态为当前可读，例如 `SOURCE_ACTIVE` 或等价状态；
- 当前 `storage_status = NAS_ONLY` 或未存在 active object version；
- 不在终态失败池的 `GOVERNANCE_REQUIRED`；
- size、mtime 在本次巡检中稳定；
- 文件大小不超过 M3Y-3 当前安全上限。

不得自动候选：

- `SOURCE_UNREADABLE`；
- `SOURCE_MISSING_PENDING / SOURCE_MISSING_CONFIRMED`；
- `SOURCE_RELOCATED_CANDIDATE`；
- `SOURCE_RETIRED`；
- 已有 active object version；
- 被项目级熔断拦住的同类失败项。

### 2. 调度语义

- 全平台只允许有限数量 active 自动对象化 job，默认建议 1 个项目 1 条连续链路。
- 当前项目完成后，调度器选择下一个 `NAS_ONLY` 候选最多、且未熔断的项目。
- 如果一个项目进入 `COMPLETED_WITH_FAILURES`，调度器继续下一个项目；失败项留在失败池。
- 如果项目触发 `CIRCUIT_OPEN`，该项目停止自动推进，其他项目继续。
- 如果对象存储不可用，调度器 fail-closed，不创建假成功 job。
- 调度器必须幂等：重复 tick 不创建重复 active job。

### 3. 巡检集成

每小时巡检完成后：

- 更新来源状态和 `last_seen_at`。
- 把可读、有效、未对象化文件计入自动候选。
- 如果自动对象化开关开启，触发一次调度 tick。
- 如果自动对象化开关关闭，只更新报告，不创建 job。

开发阶段不需要真实等待 1 小时；专项脚本可以调用内部接口或测试 hook 触发一次巡检完成后的调度流程。

### 4. 覆盖率报告

对象存储页面只保留高信号信息：

- 全平台对象化率；
- 当前正在处理的项目；
- 下一个项目；
- 已对象化、仍在 NAS、失败池、治理项；
- 项目列表：项目、总数、已对象化、NAS_ONLY、失败池、治理项、状态。

不要堆叠教程文字。普通用户不可见全平台控制；超级管理员可看到开始、暂停、继续、失败池和诊断。

## 四、接口建议

可复用现有 queue API；如需新增，建议使用：

- `GET /api/data-steward/storage-objectification-autopilot/status`
- `POST /api/data-steward/storage-objectification-autopilot:start`
- `POST /api/data-steward/storage-objectification-autopilot:pause`
- `POST /api/data-steward/storage-objectification-autopilot:resume`
- `POST /api/data-steward/storage-objectification-autopilot:tick`

所有写接口必须：

- 后端强制超级管理员；
- `confirmed=true`；
- 写审计；
- 不返回真实 NAS 路径、bucket、object key、storage URI、SQL、raw row、token 或 secret。

## 五、数据与迁移

优先复用 M3X-Q / M3Y-3 队列表。

只有在无法可靠表达 autopilot 状态时才新增 V51，例如：

- 全局 autopilot 状态；
- 上次调度项目；
- 暂停原因；
- 最近一次巡检触发时间；
- 调度 lease。

如新增 V51，必须：

- 不修改 V34/V36/V45/V47/V49/V50；
- 当前源码迁移校验通过；
- 临时空库全量迁移通过；
- 只在隔离候选 schema 验证，不发布正式库。

## 六、验收脚本

新增：

`scripts/dev/check-m3y4-auto-enqueue-coverage-closure.sh`

至少验证：

1. 普通用户查看/启动/暂停/继续 autopilot 均被 403 拒绝。
2. 对象存储不可用时不创建 job，不假成功。
3. 巡检发现新可读 NAS_ONLY 文件后，自动候选数增加。
4. 自动 tick 为第一个可执行项目创建连续对象化 job。
5. 重复 tick 不创建重复 active job。
6. 当前项目完成后，自动进入下一个项目。
7. 当前项目失败池或熔断不阻塞其他项目。
8. 已有 active object version 的文件不重复上传。
9. `SOURCE_UNREADABLE`、`SOURCE_MISSING_CONFIRMED`、`SOURCE_RETIRED`、歧义治理项不会自动入队。
10. 失败池、M3Y-3 续批和 2GB 流式能力不回归。
11. 覆盖率报告能区分：已对象化、NAS_ONLY、失败池、源缺失/不可读、治理歧义。
12. 禁出字段扫描通过。
13. 18185 候选资源、隔离 schema、临时账号、临时 MinIO 和 `/tmp` 夹具全部清理。
14. 正式 8080、正式数据库、项目 518 快照前后一致。

## 七、必跑回归

- 后端 clean test / package；
- 前端 build；
- 候选健康检查；
- M3Y-4 专项；
- M3Y-3：`27/0`；
- M3Y-2B：`52/0`；
- M3Y-1：`47/0`；
- M3X-Q：`43/0`；
- M3G-8：`7/0`；
- file-access：`18/0`；
- INT-BE / 协同安全回归；
- `git diff --check`、`git diff --cached --check`。

## 八、禁止事项

- 不直接执行正式全项目对象化。
- 不软退役真实 518 台账。
- 不物理删除、移动、重命名或覆盖真实 NAS 文件。
- 不把一次巡检失败当作永久缺失。
- 不跳过失败池、熔断和权限门禁。
- 不做 M3Y-5 的对象主存切换、逻辑目录重构或 multipart 上传会话。
- 不做 M3Y-6 的备份恢复、NAS 退役或物理清理。
- 不做 BIM-LW2、正文解析、向量索引或 Hermes 正文问答。

## 九、完成定义

M3Y-4 完成后，平台应具备：

- 巡检后自动识别可对象化文件；
- 超级管理员一键开启后台自动对象化；
- 平台按项目顺序持续推进；
- 单项目失败不会拖垮全平台；
- 覆盖率和失败池可解释；
- 候选隔离验证通过；
- 正式环境未被隐式修改。

正式全项目对象化执行必须在 M3Y-4 产品能力验收后，由主 agent 另行生成 rollout prompt，等待用户确认。
