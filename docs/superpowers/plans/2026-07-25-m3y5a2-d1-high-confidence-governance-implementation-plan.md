# M3Y-5A2-D1 高置信度文件治理实施计划

日期：2026-07-25

状态：用户已批准设计，待隔离候选开发与独立验收

## 1. 完成目标

本批不替换现有对象化队列，也不暂停正式 Autopilot。目标是在 Worker 持续处理健康文件的同时：

- 自动重试来源稳定、对象存储暂时失败的历史任务。
- 自动重分类历史未分类失败。
- 自动处理证据唯一的改名、移动和对象字节复用。
- 把无法安全判断的问题聚合为项目管理员可处理的治理组。
- 在“资产治理 / 数据质量”展示原因、证据、建议动作和整改入口。
- 通过通知中心把待处理治理组发送给对应项目管理员。

“每项目不超过 100 个”的口径是人工治理组数，不是受影响文件数。任何自动决策仍必须满足完整 SHA-256、项目隔离、来源稳定、业务引用和对象可读性门禁。

## 2. 固定边界

- 正式 `8080`、正式数据库、正式 MinIO 和 NAS 文件在开发/验收阶段只读不动。
- 正式 Worker 继续运行，不创建第二套队列、Worker、Repository 或对象化状态机。
- 候选只在 `18184 + 隔离 schema + 一次性 MinIO + 临时 NAS 夹具` 验证。
- 不因同名、相同大小或 quick fingerprint 自动合并。
- SHA-256 相同只允许复用不可变对象字节；逻辑目录、业务文件、权限、版本和交付关系保持独立。
- 不删除 MinIO 对象，不永久删除台账，不静默回退 NAS。
- API、页面、日志不得返回真实路径、bucket、object key、storage URI、SQL、token、secret 或 raw row。

## 3. 依赖与迁移裁决

- `M3Y-5A2` 候选提交：`a0e2071cb7fa4ad438a905c2d562c9b036aaadd6`。
- `M3Y-5A2` 继续占用 `V60__m3y5a2_dynamic_nas_source_binding.sql`。
- 独立审查已证明 V60 治理项缺少可安全执行人工确认所需的稳定候选身份、规则版本和执行快照，因此 `V61` 分配给 M3Y-5A2-D1。
- 未合入的 BIM-LW `V60` 与 collaboration field upload `V61` 后续整体顺延为 `V62` 及之后的空闲版本，不得抢占 M3Y 数据底座版本。
- V60 不得在集成后修改；D1 只通过 V61 增量补齐规则版本、聚合键、稳定候选引用、执行快照和回滚证据。

## 4. 子批次

### D1-0：M3Y-5A2 基线集成门禁

Owner：main agent + 独立 test agent

任务：

1. 在最新 main 上评审 `a0e2071c` 的产品代码、V60、脚本和报告。
2. 修复候选中“唯一 file-key 或 checksum 命中后立即改绑”的 P0：观察阶段只能生成证据候选，完整递归扫描成功和连续两次稳定门禁完成后才允许应用。
3. 验证动态来源绑定、连续两次稳定观察、内容变化新版本和对象缺失修复语义。
4. 检查 V60/V61 在 fresh V1-V61 和 V59-V61 两条隔离迁移路径，并覆盖历史多 active version 与非 SHA-256 checksum 夹具。
5. 确认正式 8080、正式数据库、正式 MinIO、NAS 和 Worker 指纹前后不变。

退出门禁：

- P0/P1 为零。
- M3Y-5A2 专项及 M3Y-4R、M3Y-3、M3G-8、file-access 回归通过。
- 无迁移冲突，无正式写入。

### D1-1：失败池重分类与安全重试

Owner：storage/data-steward 后端

任务：

1. 新增稳定的失败分类策略，至少覆盖：
   - `AUTO_RETRY`
   - `RECLASSIFY_AND_RETRY`
   - `WAIT_SOURCE_STABILITY`
   - `GOVERNANCE_REQUIRED`
   - `OBJECT_REPAIR_REQUIRED`
   - `PROJECT_CIRCUIT_OPEN`
   - `GLOBAL_PAUSED`
2. 对旧 `UNCLASSIFIED / UNSET` 项执行只读重分类。
3. 来源当前可读、大小一致且通过门禁的历史失败进入幂等重试候选。
4. 源缺失、歧义或业务引用冲突退出 Worker 热循环，进入治理池。
5. 单项失败不得终止后续 item 或其他项目。

隔离首批证据：

- 30 条对象存储临时失败。
- 4 条来源仍可读的历史未分类失败。
- 55 条源缺失项必须保持治理状态，不得伪装可重试。

### D1-2：高置信度来源治理与对象复用

Owner：storage/data-steward 后端

任务：

1. 唯一改名/移动规则保留原 `fileId / assetUuid`，只更新动态来源绑定。
2. 同项目、完整 SHA-256、大小一致且对象通过 Range 校验时复用不可变对象字节。
3. 为不同业务文件保留独立 revision、逻辑目录、权限和审计。
4. 对无业务引用、来源确认缺失的历史重复台账生成可回滚软退役候选。
5. 所有自动动作保存规则版本、证据哈希、执行快照和审计。

禁止：

- 同名自动合并。
- 多活动路径自动退役。
- 跨项目候选。
- 有引用记录自动软退役。

### D1-3：治理组聚合与查询接口

Owner：data-steward 后端查询

任务：

1. 按项目、问题类型、候选集合、目录迁移模式、证据版本和建议动作聚合治理项。
2. 同时返回 `totalGroups` 和 `affectedFileCount`。
3. 支持治理组分页、筛选、展开成员和单组详情。
4. 每组返回稳定原因码、用户可读原因、置信度、候选数量、证据时间、建议动作和状态。
5. 项目管理员只能查询自己管理的项目；超级管理员可查全局。
6. 超过 100 组时返回明确超限状态和无法继续自动收敛的原因。

### D1-4：人工整改与通知闭环

Owner：data-steward 后端 + notification 适配

任务：

1. 人工动作：
   - 确认改名/移动候选。
   - 标记独立副本。
   - 请求重新巡检。
   - 确认无引用历史重复台账软退役。
   - 暂缓。
2. 所有动作必须 `confirmed=true`、行版本校验、实时项目权限和审计。
3. 通知按“项目 + 原因 + 证据哈希”幂等聚合。
4. 发送给当前项目管理员；无项目管理员时回退超级管理员。
5. 通知跳转到数据质量对应筛选；治理项解决后自动关闭。

### D1-5：数据质量前端

Owner：frontend/data-steward

允许修改：

- `frontend/src/modules/data-steward/pages/AssetQualityOverviewPage.vue`
- 必要的同模块 API、类型和样式文件
- 专项前端测试

页面要求：

- 在现有数据质量页内增加“文件来源与对象化”视图，不新开一级页面。
- 默认展示项目、治理组、代表文件、受影响文件数、问题、原因、置信度、建议动作和状态。
- 支持筛选、展开成员和经二次确认的整改动作。
- 不堆叠底层技术字段，不显示真实路径或存储坐标。
- 通知入口能恢复项目与治理组上下文。

### D1-6：专项验收与正式灰度门禁

Owner：独立 test agent

新增脚本建议：

`scripts/dev/check-m3y5a2-d1-high-confidence-governance.sh`

必须验证：

1. 历史失败重分类准确，34 条可恢复样本进入候选，55 条源缺失保持治理。
2. 正常 Worker item 不受治理逻辑影响。
3. 唯一 SHA 改名/移动保持原资产身份。
4. 相同对象字节复用但业务文件独立。
5. 同名不同 SHA、多活动路径、有引用和跨项目全部拒绝自动治理。
6. 治理组数与受影响文件数分别准确。
7. 项目管理员权限、通知去重、跳转和解决关闭通过。
8. NAS 文件 size/mtime 不变，MinIO 不删除、不覆盖。
9. 敏感字段扫描通过。
10. 所有指定历史回归通过。

## 5. 集成与提交策略

建议拆为可回滚提交：

1. `docs(m3y): plan high-confidence file governance`
2. `feat(m3y): classify objectification failures safely`
3. `feat(m3y): apply high-confidence source governance`
4. `feat(m3y): expose grouped governance workflow`
5. `feat(frontend): add source governance to data quality`
6. `test(m3y): verify high-confidence governance isolation`

每个开发 agent 只提交自己负责的文件；main agent 逐提交评审后集成，不使用 `git add -A`。

## 6. 正式启用顺序

```text
隔离验收 P0/P1=0
-> 正式只读 dry-run
-> 人工核对规则分布
-> 20 至 50 条高置信度灰度
-> 验证台账、对象、Range、审计和回滚
-> 观察至少一次完整巡检与一个 Autopilot 调度周期
-> 用户批准扩大范围
```

开发完成不代表正式启用。未经上述门禁，不得自动修改正式台账。

## 7. M3Y 最终完成定义

全平台对象化 `100%` 必须同时满足：

- 有效文件分母全部具备真实可读 active object version。
- `NAS_ONLY=0`。
- Worker 失败池、对象修复项和待治理项为零。
- 无法恢复的历史重复台账已人工确认、可审计且可回滚地软退役。
- 所有对象通过存在性、大小、checksum 和最小 Range 抽检。
- 覆盖率报告公开软退役数量，不通过调整分母制造完成率。

本批目标是减少人工决策量并打通治理闭环，不得将候选开发或 Worker 持续运行描述为 M3Y 已完成。
