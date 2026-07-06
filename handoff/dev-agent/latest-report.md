# 开发 Agent 最新报告：REMOTE-DEMO-1 外网模型演示网关准备

## 1. 本轮目标

为 `https://datahub.zhuoyusmart.top` 准备外网模型演示入口。云服务器只作为 HTTPS 展示网关；本地后端继续访问本地 MySQL、NAS MinIO 和葛兰岱尔 Station。

## 2. 完成内容

- 新增远程演示部署包脚本：
  - `scripts/deploy/remote-demo/build-remote-demo-bundle.sh`
  - `scripts/deploy/remote-demo/install-cloud-gateway.sh`
  - `scripts/deploy/remote-demo/check-remote-demo.sh`
- 新增 Caddy 网关模板：
  - 前端静态文件由云服务器托管。
  - `/api/*` 代理到本地后端 Tailscale 地址。
  - `/Tools/output/model/*` 代理到本地后端，保证 Viewer 模型输出走同源公网地址。
  - `/api/visualization-adapter/glandar/static/*` 代理到本地后端，保证葛兰岱尔引擎脚本走同源公网地址。
- 新增交接说明：
  - `handoff/main-agent/remote-demo-1/README.md`
- 已生成一次部署包：
  - `tmp/remote-demo-1/zhuoyu-datahub-remote-demo.tar.gz`

## 3. 验证结果

```text
本地后端健康检查              PASS {"status":"UP"}
本地前端访问                  PASS
远程部署脚本语法检查          PASS
git diff --check              PASS
前端构建并生成部署包          PASS
部署包内容检查                PASS
```

补充说明：当前本机未安装 Tailscale，所以下一步需要先完成本机和云服务器的 Tailscale 组网，再把 `remote-demo.env` 里的后端目标改成真实 Tailscale 地址。

## 4. 待用户提供

- 云服务器公网 IP。
- 云服务器 SSH 登录方式。
- `datahub.zhuoyusmart.top` 的 DNS A 记录配置权限，或由用户按云服务器公网 IP 添加。
- 本机安装并登录 Tailscale 后生成的 Tailscale IP / MagicDNS 名称。

# 开发 Agent 最新报告：FM-PERF-1 文件管理目录缓存与后台预加载

## 1. 本轮目标

缓解文件管理进入项目、切换文件夹时的等待感。采用前端短时内存缓存和后台预加载，让用户返回刚看过的目录或进入相邻目录时更快看到结果。

## 2. 完成内容

- 文件管理器新增目录直接子项短时缓存：
  - 缓存维度包含项目、目录、筛选条件、分页。
  - 命中缓存时先立即回填当前文件夹内容，再后台刷新真实数据。
- 新增后台预加载：
  - 当前目录加载完成后，自动预取前几个直接子文件夹。
  - 预加载失败不会打断用户当前浏览。
- 写后与刷新失效：
  - 上传、新建、移动、重命名、移入回收站、批量操作、手动刷新、切换项目、重置视图时都会清空缓存。
  - 避免目录变动后继续看到旧数据。
- 新增专项检查脚本：
  - `scripts/dev/check-fm-perf1-file-browser-cache.sh`

## 3. 验证结果

```text
FM-PERF-1 专项脚本                         PASS=6 FAIL=0
前端构建                                  PASS
后端健康检查                              PASS {"status":"UP"}
M3G-8 对象优先读取回归                     PASS=7 FAIL=0
Phase2 Batch4 file-access 回归（503/506）  PASS=18 FAIL=0
git diff --check                          PASS
```

## 4. 当前状态

- 本轮只改前端文件管理器、专项脚本和开发报告。
- 未修改后端、数据库迁移或 `docs/**`。
- 未新增界面说明文案。
- 未触碰真实 NAS 文件。
- 未新增 Hermes、BIM、parser 或 indexing 能力。

# 开发 Agent 最新报告：MD-GATE 历史项目工程主数据降噪

## 1. 本轮目标

避免既有历史 NAS 项目继续被引导到不适合当前阶段的“工程主数据 / 交付闭环”流程里。新项目和已确认工程主数据的项目保持原逻辑；历史项目默认聚焦文件管理、BIM 协同和质量治理。

## 2. 完成内容

- 新增项目治理模式判断：
  - `STANDARD`：新项目或已初始化工程主数据项目。
  - `LEGACY_ASSET_ONLY`：真实 NAS 历史项目，已有文件资产，但尚未建立工程主数据。
- 项目工作台按模式展示入口：
  - 历史项目隐藏“工程主数据 / 交付闭环 / 档案目录”一级入口。
  - 历史项目首页进度改为“文件 / BIM / 治理”。
  - 历史项目不再显示“工程主数据待确认”作为主状态。
- 直接访问旧链接时增加保护：
  - 历史项目若从旧链接进入 `master-data / delivery / archive`，会自动回到文件管理。
- 新增专项检查脚本：
  - `scripts/dev/check-md-gate-project-governance-mode.sh`

## 3. 验证结果

```text
MD-GATE 专项脚本                         PASS=8 FAIL=0
前端构建                                  PASS
后端健康检查                              PASS {"status":"UP"}
M3G-8 对象优先读取回归                     PASS=7 FAIL=0
Phase2 Batch4 file-access 回归（503/506）  PASS=18 FAIL=0
git diff --check                          PASS
```

补充说明：`check-phase2-batch4-file-access.sh` 默认项目 1/2 在当前库中不适用，本轮按真实项目 `503/506` 运行并通过；同时按脚本预期恢复了本地测试账号 `delivery.engineer` 的 ACTIVE 状态。

## 4. 当前状态

- 本轮只改前端和专项脚本。
- 未修改后端、数据库迁移或 `docs/**`。
- 未触碰真实 NAS 文件。
- 未新增 Hermes、BIM、parser 或 indexing 能力。
- 后端和前端保持运行：
  - 后端：`http://127.0.0.1:8080`
  - 前端：`http://127.0.0.1:5173`

# 开发 Agent 最新报告：UI-TIMEOUT-F1 全局超时弹窗与对象化慢请求修复

## 1. 本轮目标

定位并修复平台频繁弹出 `timeout of 10000ms exceeded` 的问题。根因是前端全局 Axios 超时仍为 10 秒，且响应拦截器会把 Axios 原始英文错误直接透传给页面；对象化覆盖率、文件服务、后台队列等较重请求也还在共用普通 10 秒等待时间。

## 2. 完成内容

- 全局请求层：
  - `frontend/src/app/http.ts` 增加统一超时识别。
  - 对 `ECONNABORTED`、`timeout`、`exceeded` 等 Axios 超时错误，统一转换为中文业务提示。
  - 页面不再直接弹出裸英文 `timeout of 10000ms exceeded`。
- 数据管家对象化接口：
  - `frontend/src/modules/data-steward/api/dataSteward.ts` 为对象化、覆盖率、盘点、队列、NAS 台账健康等慢接口增加专用 timeout。
  - 只读状态类接口使用 `45s`。
  - 控制类 / dry-run / 创建任务 / 暂停继续重试类接口使用 `120s`。
  - 全站默认请求仍保持 `10s`，没有粗暴放大全局超时时间。
- 新增自检脚本：
  - `scripts/dev/check-ui-timeout-handling.sh`
  - 检查全局超时提示是否业务化，以及对象化慢接口是否覆盖专用 timeout。

## 3. 验证结果

```text
UI timeout 自检脚本                         PASS=8 FAIL=0
前端构建                                    PASS
后端健康检查                                PASS {"status":"UP"}
M3G-8 对象优先读取回归                       PASS=7 FAIL=0
git diff --check                            PASS
```

补充说明：额外运行 `M3X-Q` 队列脚本时，当前真实后台 worker 正在持续对象化文件，导致脚本中“dry-run 期间对象数不能变化”的断言被并发任务打断。已确认队列处于 `RUNNING`，全平台对象化率约 `20.48%`，本轮未暂停后台对象化。

## 4. 当前状态

- 本轮未修改后端、数据库迁移或 `docs/**`。
- 未触碰真实 NAS 文件。
- 未触发 Hermes、BIM、parser 或 indexing。
- 后端和前端保持运行：
  - 后端：`http://127.0.0.1:8080`
  - 前端：`http://127.0.0.1:5173`

# 开发 Agent 最新报告：M3X-Q-F2 对象化队列失败池与不中断推进修复

## 1. 本轮目标

修复对象化后台队列“某个文件失败后可能拖住后续对象化”的问题。新口径是：单个文件失败只进入失败池，后台队列继续处理后面的文件；已取消任务中的历史残留待处理项不再污染队列状态。

## 2. 完成内容

- 后端队列处理：
  - `processQueueJob` 不再因为某个 item 失败就把整个 job 标记为 `FAILED` 并停止。
  - 失败文件仍保留为 item 级 `FAILED`，进入失败池，后续可用现有“重试失败项”能力单独处理。
  - `continueOnFailure` 字段继续兼容旧请求，但后台 worker 现在默认按“失败不中断”口径推进。
- 历史残留清理：
  - 新增取消任务归一化：`CANCELED` job 下残留的 `PENDING / RUNNING` item 会自动转为 `SKIPPED`。
  - 队列总览、任务列表、任务详情和 worker 轮询都会先做这一步轻量清理。
- 队列展示口径：
  - 队列项目进度不再把已取消任务的残留项算入 queued/running/failed。
  - 项目存在失败池时，不再以 `HAS_FAILED_MIGRATION` 阻断整个项目继续对象化；可读的剩余文件仍显示为可继续。
  - 队列提示文案补充“单个文件失败会进入失败池，不会阻断后续文件继续对象化”。
- 专项脚本增强：
  - `scripts/dev/check-m3xq-objectification-background-queue.sh` 增加断言：
    - 已取消任务不会残留待处理项污染队列状态。
    - 失败池项目不再因单个失败项阻断全项目对象化。

## 3. 验证结果

```text
后端构建                                      PASS
后端健康检查                                  PASS {"status":"UP"}
M3X-Q 对象化后台队列专项                       PASS=43 FAIL=0
M3G-8 对象优先读取回归                         PASS=7 FAIL=0
Phase2 Batch4 file-access 回归（503/506）      PASS=18 FAIL=0
git diff --check                              PASS
```

## 4. 当前状态

- 旧取消任务残留待处理项已自动清理为 0。
- 当前失败池项目不会阻断整体对象化：
  - C塔：`READY_WITH_FAILURE_POOL`
  - 福城南产业片区 11-20-02 宗地：`READY_WITH_FAILURE_POOL`
  - 香港项目：`READY_WITH_FAILURE_POOL`
- 本轮没有移动、删除、重命名或覆盖真实 NAS 文件。
- 没有读取文件正文，没有触发 Hermes、BIM、parser 或 indexing。
- 没有修改 `docs/**`。
- 当前服务保持运行：
  - 后端：`http://127.0.0.1:8080`
  - 前端：`http://127.0.0.1:5173`

# 开发 Agent 最新报告：AUTH-2 项目权限矩阵与经营数据可见性收口

## 1. 本轮目标

把员工权限从“只有三个角色名称”优化为更直观的项目权限矩阵：每个员工对每个项目可以是无权限、只读、参与或管理。同时收紧项目经营数据边界，只有超级管理员和项目管理角色能查看、修改合同额、已回款和回款进度。

## 2. 完成内容

- 后端权限口径：
  - 项目授权选项返回 `只读 / 参与 / 管理`，对应现有 `PROJECT_VIEWER / DELIVERY_ENGINEER / PROJECT_ADMIN`。
  - 不新增数据库角色表，不破坏现有文件、交付、对象存储权限判断。
  - `business-profile` 增加 `financialVisible`，用于明确当前账号是否能看经营金额。
  - 非管理角色读取项目经营信息时，合同额、预算、已回款、回款进度、预计回款日期、阶段回款和备注等经营敏感字段返回空值。
  - 修改经营信息仍只允许超级管理员或该项目 `PROJECT_ADMIN`。
- 项目列表脱敏：
  - 项目管理页使用的项目列表接口也按当前用户项目角色脱敏经营摘要。
  - 参与/只读用户不再通过项目卡片看到合同额或回款进度。
- 管理中心 UI：
  - 员工授权抽屉改为项目权限矩阵。
  - 支持项目多选后批量设为无权限、只读、参与或管理。
  - 顶部展示可见项目、只读、参与、管理数量。
  - 保存时仍复用现有项目角色接口，只提交有权限的项目。
- 项目页 / 项目管理页：
  - 管理角色显示合同金额和回款进度。
  - 只读/参与角色显示项目进度、计划交付、成员数、文件数等非经营敏感信息。
- 新增专项脚本：
  - `scripts/dev/check-auth2-project-permission-matrix.sh`

## 3. 验证结果

```text
后端构建                                      PASS
前端构建                                      PASS（仅既有 Vite chunk warning）
后端健康检查                                  PASS {"status":"UP"}
AUTH-2 项目权限矩阵专项                       PASS=8 FAIL=0
PLM-2 项目经营台账回归                        PASS=12 FAIL=0
M3G-8 对象优先读取回归                         PASS=7 FAIL=0
Phase2 Batch4 file-access 回归（503/506）      PASS=18 FAIL=0
git diff --check / staged diff check            PASS
```

## 4. 边界确认

- 没有新增数据库迁移，没有新增权限表。
- 没有改变真实 NAS 写入、对象存储、BIM、Hermes 或飞书同步主链路。
- 非管理角色的经营金额脱敏在后端完成，不只靠前端隐藏。
- 响应未暴露真实 NAS 路径、bucket、object key、storage_uri、SQL、raw row、token 或 secret。
- 当前服务保持运行：
  - 后端：`http://127.0.0.1:8080`
  - 前端：`http://127.0.0.1:5173`

# 开发 Agent 最新报告：NOTIF-2 角色定向站内通知接入

## 1. 本轮目标

把之前预留在平台里的可接入提醒真正接入通知中心。重点先落地两类确定可用、不会扰民的提醒：

- 项目回款临期或逾期：推送给对应项目的项目管理员。
- 对象化后台队列失败：推送给超级管理员。

这批仍然只做站内通知，不接飞书、短信、邮件或外部机器人。

## 2. 完成内容

- 扩展通知服务：
  - 支持按项目角色发送通知，例如只发给某项目的 `PROJECT_ADMIN`。
  - 支持按通知 code 前缀自动收起已恢复的提醒，避免同类消息长期挂在通知中心。
- 新增系统提醒刷新服务：
  - 后台默认每小时刷新一次。
  - 超级管理员可手动调用 `POST /api/data-steward/notifications/system:refresh` 立即刷新。
- 接入项目回款提醒：
  - 项目经营台账里 `expected_payment_date` 距今天 3 天内且未完成回款时，通知项目管理员。
  - 已逾期时升级为 `CRITICAL`。
  - 回款完成后，同项目催款通知会自动收起。
- 接入对象化失败提醒：
  - 后台对象化队列存在 `FAILED` 文件时，通知超级管理员进入对象存储控制台处理。
  - 失败项清空后，同类通知会自动收起。
- 修正文案：
  - 飞书回填里的“催款提醒”不再写“后续占位”，改为“通知中心会自动提醒项目管理员”。
- 新增专项脚本：
  - `scripts/dev/check-notif2-role-notifications.sh`

## 3. 验证结果

```text
后端构建                                      PASS
前端构建                                      PASS（仅既有 Vite chunk warning）
后端健康检查                                  PASS {"status":"UP"}
NOTIF-2 角色定向通知专项                       PASS=7 FAIL=0
NOTIF-1 站内通知回归                           PASS=6 FAIL=0
M3G-8 对象优先读取回归                         PASS=7 FAIL=0
Phase2 Batch4 file-access 回归（503/506）      PASS=18 FAIL=0
git diff --check / staged diff check            PASS
```

## 4. 边界确认

- 没有新增数据库表；复用 `core_notifications`。
- 没有读取文件正文，没有触发 Hermes 正文问答、BIM 解析、parser 或 indexing。
- 没有移动、删除、重命名或覆盖真实 NAS 文件。
- 通知响应未暴露真实 NAS 路径、bucket、object key、storage_uri、SQL、raw row、token 或 secret。
- 当前服务保持运行：
  - 后端：`http://127.0.0.1:8080`
  - 前端：`http://127.0.0.1:5173`

# 开发 Agent 最新报告：NOTIF-1 站内通知后端接口与 NAS 挂载提醒

## 1. 本轮目标

把当前占位的通知入口落成可用的站内通知能力，并让 NAS 挂载/映射不可达这类问题能进入通知中心，后续不再只靠人工发现。

## 2. 完成内容

- 新增通知表迁移：
  - `V41__notif1_core_notifications.sql`
  - 记录接收人、通知类型、级别、标题、正文、动作入口、已读时间、恢复时间。
- 新增通知后端接口：
  - `GET /api/core/notifications`
  - `GET /api/core/notifications/unread-count`
  - `PATCH /api/core/notifications/{notificationId}:read`
  - `PATCH /api/core/notifications:read-all`
- 新增通知服务：
  - 支持查询我的通知、未读数、单条已读、全部已读。
  - 支持后台按稳定 code 更新系统提醒，避免同一类 NAS 告警反复刷屏。
- 接入 NAS 巡检：
  - 巡检发现 NAS 映射目录不可达时，向超级管理员生成 `NAS_MOUNT_UNAVAILABLE` 通知。
  - 巡检恢复可达时，会把同类超级管理员通知标记为已恢复。
  - 通知内容只描述业务状态，不返回真实 NAS 路径。
- 前端顶部铃铛改为真实通知入口：
  - 显示未读角标。
  - 展示最近通知。
  - 支持单条已读和全部已读。
  - 支持点击通知跳转到对应页面。
- 新增专项脚本：
  - `scripts/dev/check-notif1-core-notifications.sh`

## 3. 验证结果

```text
后端构建                                      PASS
前端构建                                      PASS（仅既有 Vite chunk warning）
后端健康检查                                  PASS {"status":"UP"}
NOTIF-1 站内通知专项                          PASS=6 FAIL=0
M3X-SCAN NAS 台账健康回归                     PASS=7 FAIL=0
Phase2 Batch4 file-access 回归（503/506）      PASS=18 FAIL=0
git diff --check                               PASS
```

## 4. 边界确认

- 未发送飞书、短信、邮件或外部推送；当前只做站内通知。
- 未暴露真实 NAS 路径、bucket、object key、storage_uri、SQL、raw row、token 或 secret。
- 未移动、删除、重命名或覆盖真实 NAS 文件。
- 未触发对象化迁移、Hermes 正文问答、BIM 解析、parser 或 indexing。
- 后端和前端服务仍保持运行：
  - 后端：`http://127.0.0.1:8080`
  - 前端：`http://127.0.0.1:5173`

# 开发 Agent 最新报告：M3X-SCAN NAS 台账对账与巡检修复

## 1. 本轮目标

修复对象化过程中反复遇到“文件不存在 / 路径不可读”的根因判断问题：平台需要先知道已登记的 NAS 映射目录是否仍可访问，不能在 NAS 未挂载或路径映射失效时继续盲目推进对象化。

## 2. 完成内容

- 新增 `GET /api/data-steward/nas-ledger/health`：
  - 返回 NAS 映射总体健康状态：`OK / DEGRADED / MOUNT_UNAVAILABLE`。
  - 返回映射可达数、不可达数、仍在 NAS 的文件数、对象化失败项数和项目级摘要。
  - 响应只返回业务状态和数量，不返回真实 NAS 路径、bucket、object key、storage_uri 或密钥。
- 对象化队列增加 NAS 台账健康提示：
  - NAS 整体不可达时提示先挂载 NAS 或修正路径映射。
  - 部分项目不可达时提示先做项目路径对账。
  - 项目跑批状态会把不可达项目标记为 `GOVERNANCE_REQUIRED`，避免继续制造失败项。
- NAS 自动巡检 worker 增加短路：
  - 每小时巡检前先判断映射目录是否可达。
  - 不可达映射会跳过本轮扫描，不再创建必然失败的扫描任务。
- 前端“资产治理 / 对象存储”页增加 `NAS 台账巡检` 摘要：
  - 顶部卡片展示可达映射数 / 总映射数。
  - 高级诊断中展示项目级状态和建议动作。
  - 普通用户仍不显示对象化控制按钮，超级管理员可见诊断。
- 新增专项脚本：
  - `scripts/dev/check-m3x-scan-ledger-health.sh`

## 3. 当前实测状态

```text
NAS 台账状态            MOUNT_UNAVAILABLE
启用映射                16
可达映射                0
不可达映射              16
总登记文件              75,205
已对象化文件            15,104
仍在 NAS 文件           60,101
对象化失败项            46
项目级摘要              16 个项目
```

解释：这说明当前对象化不是 MinIO 本身坏了，而是平台后端目前看不到已登记的 NAS 映射目录。应先恢复 NAS 挂载或修正路径映射，再继续跑 NAS_ONLY 文件对象化。

## 4. 验证结果

```text
后端构建                                      PASS
前端构建                                      PASS（仅既有 Vite chunk warning）
后端健康检查                                  PASS {"status":"UP"}
M3X-SCAN NAS 台账健康专项                     PASS=7 FAIL=0
M3G-8 对象优先读取回归                         PASS=7 FAIL=0
Phase2 Batch4 file-access 回归（503/506）      PASS=18 FAIL=0
git diff --check                               PASS
```

## 5. 边界确认

- 未执行新的对象化任务。
- 未移动、删除、重命名或覆盖真实 NAS 文件。
- 未读取 PDF / Office / DWG / RVT / IFC 正文。
- 未新增 Hermes、BIM、parser、indexing 能力。
- 接口和脚本禁出字段扫描未发现真实 NAS 路径、bucket、object key、storage_uri、SQL、raw row、token 或 secret 泄露。

# 开发 Agent 最新报告：UX4-C 项目管理作为总根目录

## 1. 本轮目标

按主 agent 确认的 UX4-C 方案，把平台全局根入口从“项目启动台”调整为“项目管理”。“项目启动台”保留为进入具体项目后的项目工作台首页。

## 2. 完成内容

- 根路由 `/` 改为进入 `/data-steward/catalog`。
- 旧 `/data-steward/assets` 保留为兼容入口，但会跳转到项目管理页。
- 登录成功、无权回退、旧全局路由兜底等默认去向改为 `data-steward-catalog`。
- 左侧菜单调整为：
  - `项目管理` 一级入口。
  - `资产治理` 下保留数据质量、对象存储、扫描任务、非标准资料治理。
  - `我的项目` 继续只展示收藏项目。
  - 管理中心、帮助中心、Hermes 助手位置不变。
- 项目上下文面包屑调整为：
  - 全局页：`项目管理`。
  - 项目默认页：`项目名 / 项目启动台`。
  - 项目文件页：`项目名 / 文件管理`。
  - 项目工程主数据页：`项目名 / 工程主数据`。
  - BIM 协同页：`项目名 / BIM 协同`。
  - 葛兰岱尔模型预览页：`项目名 / BIM 协同 / 模型文件名`。
- 左上角品牌名从“卓羽智能数据中台”改为“卓羽智能”。

## 3. 边界确认

- 本批只改前端路由、壳层菜单、面包屑、展示文案和必要交接报告。
- 未改后端、数据库迁移、接口语义、权限规则。
- 未触碰 NAS、MinIO、Hermes、BIM 解析、飞书同步逻辑。
- 当前工作区原本已有多批次未提交改动，本批未主动 stage，收口时需要按 UX4-C 范围隔离提交。

## 4. 验证结果

```text
前端构建                                      PASS（仅既有 Vite chunk warning）
后端健康检查                                  PASS {"status":"UP"}
M3G-8 对象优先读取回归                         PASS=7 FAIL=0
Phase2 Batch4 file-access 回归（503/506）      PASS=18 FAIL=0
git diff --check                               PASS
```

# 开发 Agent 最新报告：PLM-3D 飞书双向回填与回款风险提醒占位

## 1. 本轮目标

完善飞书项目统计表和平台项目属性的“双端互通”。

本轮新增的是“平台 -> 飞书”的回填方向：管理员在平台维护项目属性后，可以先预览将要回填到飞书的字段，再人工确认写入飞书多维表格。同时新增回款风险提示：预计回款日临近或已逾期时，平台生成催款提醒占位，后续可以接站内通知或飞书机器人。

## 2. 完成内容

- 飞书客户端新增受控更新能力：
  - `PUT /bitable/v1/apps/{appToken}/tables/{tableId}/records/{recordId}`
  - 只由平台后端调用，前端不接触 token / secret。
- 新增平台到飞书回填接口：
  - `POST /api/data-steward/projects/business-profiles/feishu-sync/bindings:preview-push`
  - `POST /api/data-steward/projects/business-profiles/feishu-sync/bindings:push`
  - `GET /api/data-steward/projects/business-profiles/feishu-sync/payment-risks`
- 回填范围只包含已经人工绑定的飞书记录，未绑定项目不会自动创建、不会自动覆盖。
- 回填字段会按飞书表已存在字段写入，例如：
  - 项目编号、项目名称、合同甲方、合同总额、币种、项目进度、回款进度、已回款、回款状态、预计回款日期、计划交付日期、风险提示、催款提醒。
- 回款风险规则：
  - 已完成回款：不提醒。
  - 未完成且预计回款日已过：`OVERDUE`。
  - 未完成且 14 天内到期：`DUE_SOON`。
  - 当前只生成通知占位，不真实发送消息。
- 项目管理页飞书弹窗新增：
  - `预览回填飞书`
  - `回填飞书表`
  - 回填预览表
  - 回款风险提示区
- 新增专项脚本：
  - `scripts/dev/check-plm3d-feishu-writeback-risk.sh`

## 3. 权限与边界

- 只有超级管理员 `admin` 可以预览或执行飞书回填。
- 普通用户访问回填预览、确认回填、回款风险接口均会被拒绝。
- 默认测试不会真实写飞书表；如需真实回填，需显式设置 `PLM3D_ALLOW_FEISHU_WRITE=1`。
- 本轮不触碰 NAS 文件、对象存储文件、BIM、Hermes、语义索引。
- 响应中未暴露飞书 token / secret、真实路径、bucket、object key、SQL 或 raw row。

## 4. 验证结果

```text
后端构建                                      PASS
前端构建                                      PASS（仅既有 Vite chunk warning）
后端健康检查                                  PASS {"status":"UP"}
PLM-3D 飞书回填与回款风险专项                 PASS=11 FAIL=0
PLM-3C-F1 已绑定飞书同步回归                  PASS=11 FAIL=0
PLM-3B 飞书直读回归                            PASS=7 FAIL=0
飞书 CSV/XLSX 项目属性导入回归                  PASS=10 FAIL=0
git diff --check                               PASS
```

## 5. 当前状态

- 后端已使用新包运行在 `http://127.0.0.1:8080`。
- 前端构建已通过，现有 5173 服务如需看到新按钮，需要使用当前前端代码重新启动或刷新构建对应服务。
- 本批提交时应只纳入 PLM-3D 相关文件，避免混入 Glandar、UX、对象化等并行改动。

# 开发 Agent 最新报告：PLM-3C-F2 回款进度阶段累计修复

## 1. 本轮目标

修复飞书导入后“回款进度”显示不准确的问题。

正确口径已经收束为：如果飞书表里存在阶段回款金额，则平台的“已回款”和“回款进度”必须按所有阶段金额累计计算，而不是优先使用飞书表里的百分比或单独的“已回款”字段。

## 2. 完成内容

- 调整飞书项目属性导入计算优先级：
  - 第一优先：`第一阶段 / 第二阶段 / 第三阶段 ...` 等阶段金额累计。
  - 第二优先：飞书表中明确填写的 `已回款 / 已收款`。
  - 第三优先：用 `回款进度` 百分比反推已回款。
- 强化 CSV/XLSX 导入回归脚本：
  - 测试数据故意设置 `回款进度=1%`、`已回款=10000`、阶段金额合计 `600000`。
  - 现在断言平台必须写入 `已回款=600000`、`回款进度=60%`，防止以后再次被百分比覆盖。
- 修复 PLM-3C 飞书绑定回归脚本误碰真实项目的问题：
  - 原脚本默认使用 `projectId=503`，会污染 105 真实项目绑定历史。
  - 现在脚本会自己创建临时项目做绑定验证，并在结束后软归档清理，不再修改真实项目绑定。
- 恢复并同步 105 项目飞书绑定：
  - 105 当前绑定记录：`rec27qEH5Ul3HB`。
  - 同步后 105 的合同额为 `379875.88`，阶段回款累计为 `67326.86`，平台回款进度为 `17.72%`。

## 3. 验证结果

```text
后端构建                                      PASS
后端健康检查                                  PASS {"status":"UP"}
飞书 CSV/XLSX 项目属性导入回归                  PASS=10 FAIL=0
PLM-3C 飞书项目映射回归                        PASS=11 FAIL=0
PLM-3C-F1 已绑定飞书同步专项                  PASS=11 FAIL=0
PLM-3B 飞书直读回归                            PASS=7 FAIL=0
105 项目数据库抽查                             PASS（回款进度=阶段累计/合同额）
```

## 4. 边界确认

- 未触碰 NAS 文件、对象存储文件、BIM、Hermes、语义索引。
- 未把飞书 token / secret / access token 写入仓库或响应。
- 旧的 105 误绑定历史记录仍保留为删除/清理状态，但 active 绑定已恢复为 `BOUND`。

# 开发 Agent 最新报告：PLM-3C-F1 已绑定飞书项目属性同步闭环

## 1. 本轮目标

本轮修复“已经在平台绑定了飞书项目记录，但平台项目属性没有实际导入”的问题。

以前的绑定只解决“这条飞书记录对应哪个平台项目”；本轮新增“同步已绑定属性”，让管理员可以先预览已绑定记录的差异，再人工确认写入平台项目经营台账。

## 2. 完成内容

- 新增已绑定记录同步接口：
  - `POST /api/data-steward/projects/business-profiles/feishu-sync/bindings:preview-sync`
  - `POST /api/data-steward/projects/business-profiles/feishu-sync/bindings:sync`
- 同步范围只包含已经人工绑定的飞书记录，不会把未绑定项目误写入平台。
- 写入仍复用现有项目属性导入逻辑，保留字段转换、差异预览、审计和权限边界。
- 确认写入必须 `confirmed=true`；未确认请求会被拒绝。
- 项目管理页的飞书绑定区新增：
  - `预览已绑定差异`
  - `同步已绑定属性`
- 项目卡片展示口径修正：
  - 首要金额从“预算”改为“合同额”，优先展示飞书表可回填的合同总额。
  - 卡片直接展示“回款”和“甲方”，避免继续把空预算 / 空负责人显示成“待维护”误导用户。
  - 右侧项目属性摘要优先展示合同甲方、合同金额、已回款和回款进度。
- 新增专项脚本：
  - `scripts/dev/check-plm3c-f1-bound-feishu-sync.sh`

## 3. 权限与边界

- 只有超级管理员 `admin` 可以预览或同步已绑定飞书项目属性。
- 普通员工、交付工程师、项目管理员均不能触发同步。
- 不自动创建平台项目。
- 不覆盖未绑定项目。
- 不触碰 NAS 文件、对象存储文件、BIM、Hermes、语义索引。
- 响应中未暴露飞书 token / secret、真实路径、bucket、object key、SQL 或 raw row。

## 4. 验证结果

```text
后端构建                                      PASS
前端构建                                      PASS（仅既有 Vite chunk warning）
后端健康检查                                  PASS {"status":"UP"}
PLM-3C-F1 已绑定飞书同步专项                  PASS=11 FAIL=0
PLM-3C 飞书项目映射回归                        PASS=10 FAIL=0
PLM-3B 飞书直读回归                            PASS=7 FAIL=0
飞书 CSV/XLSX 项目属性导入回归                  PASS=10 FAIL=0
M3G-8 对象优先读取回归                         PASS=7 FAIL=0
Phase2 Batch4 文件访问安全回归                  PASS=18 FAIL=0（显式使用真实项目 503/506）
git diff --check                               PASS
git diff --cached --check                      PASS
```

## 5. 当前状态

- 本机已读到已绑定记录，并验证确认后可以同步到平台项目属性。
- 项目管理卡片已改为展示飞书实际可回填的合同额、回款和甲方。
- 后端仍运行在 `http://127.0.0.1:8080`。
- 本批只应提交 PLM-3C / PLM-3C-F1 范围文件，避免混入 Glandar、全局搜索、对象化等并行改动。

# 开发 Agent 最新报告：PLM-3C 飞书项目与平台项目映射绑定

## 1. 本轮目标

本轮完成 `PLM-3C：飞书项目与平台项目映射绑定`。

飞书表里的“合同项目名称 / 项目编号”和 NAS 里的本地项目文件夹不一定同名，所以不能只靠名称自动匹配。本批新增一层“人工绑定关系”：管理员先把某条飞书项目记录绑定到平台项目，后续飞书导入预览和确认导入就优先按这个绑定关系匹配项目。

## 2. 完成内容

- 新增飞书项目映射接口：
  - `POST /api/data-steward/projects/business-profiles/feishu-sync/bindings`
  - `POST /api/data-steward/projects/business-profiles/feishu-sync/bindings:bind`
  - `POST /api/data-steward/projects/business-profiles/feishu-sync/bindings:unbind`
- 飞书导入匹配优先级调整为：
  - 飞书记录绑定
  - 项目编号
  - 项目名称
- 项目管理页的飞书导入弹窗增加“项目映射绑定”区：
  - 可查看飞书记录。
  - 可选择平台项目进行绑定。
  - 可解除绑定。
  - 绑定 / 解绑都要求人工确认。
- 修复飞书多维表格富文本字段读取：
  - 飞书返回 `{ value: [{ text: ... }] }` 时，现在会提取可读文本，不再把 JSON 当成项目编号。
- 修复飞书绑定表软删除唯一键问题：
  - 新增 `V40__plm3c_feishu_binding_delete_token.sql`。
  - 解绑后的历史记录保留，但不会阻塞同一项目再次绑定。

## 3. 权限与边界

- 只有超级管理员 `admin` 可以查看、绑定、解绑飞书项目映射。
- 普通员工、交付工程师、项目管理员均不能查看或管理飞书映射。
- 不自动创建平台项目。
- 不自动覆盖无法匹配的项目。
- 不把飞书 token / secret / access token 写入仓库或响应。
- 不触碰 NAS 文件、对象存储文件、BIM、Hermes、语义索引。

## 4. 验证结果

```text
后端构建                                      PASS
前端构建                                      PASS（仅既有 Vite chunk warning）
后端健康检查                                  PASS {"status":"UP"}
PLM-3C 飞书项目映射专项                        PASS=10 FAIL=0
PLM-3B 飞书直读回归                            PASS=7 FAIL=0
飞书 CSV/XLSX 项目属性导入回归                  PASS=10 FAIL=0
M3G-8 对象优先读取回归                         PASS=7 FAIL=0
Phase2 Batch4 文件访问安全回归                  PASS=18 FAIL=0（显式使用真实项目 503/506）
git diff --check                               PASS
git diff --cached --check                      PASS
```

## 5. 注意事项

- 当前工作区仍有历史 / 并行批次改动，例如 Glandar、全局搜索、对象化、测试报告等文件；本批不会回退这些改动。
- 收口提交时建议只纳入 PLM-3C 范围文件，避免混入历史改动。

# 开发 Agent 最新报告：PLM-3B 飞书多维表格 API 只读直连同步

## 1. 结论

PLM-3B 已完成开发与自测。平台现在支持通过后端受控接口直接读取飞书多维表格，生成项目属性导入预览；人工确认后才会把匹配成功的项目属性写入平台。当前本机未注入飞书应用凭证时，接口会安全返回“未配置”，不会 500，也不会影响已有 CSV / XLSX 导入能力。

## 2. 完成内容

- 新增飞书多维表格配置与后端 Client：
  - `delivery.feishu.bitable.*`
  - 通过飞书开放平台获取租户访问凭证并读取 Bitable records。
  - 凭证、访问令牌、表格底层标识不返回前端。
- 新增受控同步接口：
  - `GET /api/data-steward/projects/business-profiles/feishu-sync/health`
  - `POST /api/data-steward/projects/business-profiles/feishu-sync/preview`
  - `POST /api/data-steward/projects/business-profiles/feishu-sync/apply`
- 同步接口权限边界：
  - 仅超级管理员 `admin` 可查看配置状态、读取飞书、确认写入。
  - 普通用户、项目成员、项目管理员均不能触发飞书表读取。
  - 写入必须 `confirmed=true`，未确认时不会读取飞书，也不会写平台。
- 前端项目管理页补充“直接读取飞书多维表格”入口：
  - 已配置时可直接读取预览。
  - 未配置时显示业务化未配置状态。
  - 手工 CSV / XLSX 导入入口保留。
- 新增专项脚本：
  - `scripts/dev/check-plm3b-feishu-bitable-direct-sync.sh`

## 3. 验证结果

```text
后端构建                                  PASS
前端构建                                  PASS（仅既有 Vite chunk warning）
后端健康检查                              PASS
PLM-3B 飞书直读专项                        PASS=7 FAIL=0
PLM-3A 飞书文件导入回归                    PASS=10 FAIL=0
PLM-2 项目经营台账回归                     PASS=12 FAIL=0
```

## 4. 边界确认

- 未把飞书 App Secret、访问凭证或任何 token 写入仓库。
- 未让前端直连飞书。
- 未自动创建项目。
- 未自动覆盖未匹配项目。
- 未触碰 NAS 文件、对象存储文件、BIM、Hermes 或语义索引。
- 响应禁出字段扫描通过：未发现真实 NAS 路径、bucket、object key、SQL、raw row、token、secret、password。

## 5. 后续建议

- 由管理员在本机安全配置中注入飞书 App ID / Secret / app_token / table_id 后，可开启 live 预览。
- 下一批 `PLM-3C` 再考虑平台回写飞书、定时同步、Webhook 或员工每日任务下发。

# 开发 Agent 最新报告：PLM-3A 飞书项目台账双向同步字段基线

## 1. 本轮目标

本轮承接“飞书项目统计表要和平台项目属性双端互通”的需求，先完成平台侧字段与同步契约基线。

本批不是直接上线飞书实时 API 定时同步；它先解决两个基础问题：

- 飞书表里的项目属性不再只能塞进备注，而是进入平台结构化字段。
- 平台具备后续和飞书记录做绑定、同步审计、双向同步状态追踪的数据表。

后续 PLM-3B 可以在此基础上接入飞书开放平台应用凭证、定时拉取、Webhook 或机器人通知。

## 2. 完成内容

- 扩展项目经营台账字段：
  - 合同甲方
  - 项目进度
  - 飞书回款进度
  - 阶段回款明细
  - 飞书记录 ID
  - 飞书最后修改时间
  - 数据来源
  - 最近同步方向
  - 最近同步时间
- 新增飞书同步绑定与同步事件表：
  - `core_project_feishu_sync_bindings`
  - `core_project_feishu_sync_events`
- 飞书 CSV / Excel 导入支持更多字段：
  - `飞书记录ID`
  - `合同甲方`
  - `项目进度`
  - `回款进度`
  - `第一阶段 / 第二阶段` 等阶段字段
- 项目管理页的项目属性维护弹窗补充上述字段。
- 项目列表摘要响应补充合同甲方、项目进度、飞书回款进度、数据来源和最近同步时间。
- 修复同步方向字段长度，避免 `FEISHU_TO_PLATFORM` 写入被截断。

## 3. 边界说明

- 当前仍未保存飞书 App Secret、Tenant Token 或机器人 Webhook。
- 当前没有让平台直接调用飞书 API。
- 当前没有自动回写飞书表格。
- 当前没有自动下发员工每日任务。
- 本批只完成平台侧字段、导入契约和同步表结构，为后续真实双向同步做底座。

## 4. 验证结果

已执行：

```text
后端构建 PASS
前端构建 PASS（仅既有 Vite chunk warning）
后端健康检查 PASS {"status":"UP"}
飞书导入专项脚本 PASS=10 FAIL=0
PLM-2 项目经营台账回归 PASS=12 FAIL=0
git diff --check PASS
git diff --cached --check PASS
```

专项脚本已验证：

- 超级管理员可创建临时项目并执行导入预览。
- 预览阶段不写入项目属性。
- `confirmed=false` 被拒绝。
- `confirmed=true` 后只写入匹配项目，不自动创建未匹配项目。
- 合同甲方、项目进度、飞书回款进度、阶段回款、飞书记录 ID、计划交付、同步来源均写入平台。
- 普通用户无法执行导入预览和确认写入。
- 导入审计日志存在。
- 响应未泄露真实路径、bucket、object key、SQL、token、secret。

## 5. 下一步建议

建议下一批进入 `PLM-3B：飞书开放平台只读同步接入`：

- 在平台安全配置中注入飞书 App ID / Secret，不写入 Git。
- 通过飞书 API 读取项目统计表记录。
- 先做只读 dry-run，对比飞书记录与平台项目属性差异。
- 人工确认后写入平台。
- 再进入 `PLM-3C` 做平台回写飞书和员工每日任务下发。

# 开发 Agent 最新报告：飞书项目统计表 → 平台项目属性导入预案

## 1. 本轮目标

本轮实现“飞书项目统计表导入项目属性”的最小闭环：先预览，不直接写库；人工确认后，只更新平台已存在且匹配成功的项目经营台账。

本轮不自动创建项目，不导入项目员工，不覆盖工程主数据，不读取 NAS 文件，不修改 `docs/**`。

## 2. 完成内容

- 新增导入预览 / 确认导入接口：
  - `POST /api/data-steward/projects/business-profiles/import-preview`
  - `POST /api/data-steward/projects/business-profiles/import-apply`
- 支持两类输入：
  - JSON 粘贴 CSV 文本
  - 上传 `.csv` / `.xlsx`
- 飞书字段映射到平台经营台账：
  - `项目编号` 优先匹配平台 `projectCode`
  - `项目名称` 作为辅助匹配
  - `合同总额` -> `contractAmount`
  - `币种` -> `currencyCode`
  - `回款进度` -> 推算 `receivedAmount`
  - `回款状态` -> 自动生成 `NOT_STARTED / PARTIAL / COMPLETED / OVERDUE / UNSET`
  - `合同甲方`、`项目进度`、`回款进度` -> 写入经营备注
- 项目管理页新增 `飞书导入` 入口，可生成导入预览表。
- 预览表显示：
  - 已匹配项目
  - 未匹配项目
  - 字段异常
  - 将要创建 / 更新 / 跳过
  - 变更字段摘要
- 确认导入时要求二次确认，且只有超级管理员可执行。

## 3. 改动文件

本轮相关文件：

- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/dto/AssetDtos.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/project/application/ProjectBusinessProfileApplicationService.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/project/controller/ProjectBusinessProfileImportController.java`
- `frontend/src/modules/data-steward/api/dataSteward.ts`
- `frontend/src/modules/data-steward/pages/AssetCatalogPage.vue`
- `scripts/dev/check-feishu-project-business-profile-import.sh`
- `handoff/dev-agent/latest-report.md`

注意：当前工作区仍有其他历史 / 并行批次改动，本轮没有回退或处理。

## 4. 权限与边界

- 超级管理员可预览和确认导入。
- 普通用户导入预览和确认导入均被拒绝。
- 未匹配项目不会自动创建。
- 预览阶段不写入项目属性。
- 确认导入后写审计日志：`project.business-profile.import`。
- 响应不返回真实 NAS 路径、bucket、object key、`storage_uri`、SQL、raw row、token、secret。

## 5. 验证结果

已执行：

```text
后端构建 PASS
前端构建 PASS（仅既有 Vite chunk warning）
健康检查 PASS {"status":"UP"}
飞书导入专项脚本 PASS=10 FAIL=0
git diff --check PASS
git diff --cached --check PASS
```

专项脚本覆盖：

- 临时项目创建。
- 飞书 CSV 预览：1 条匹配，1 条未匹配。
- 预览阶段不写库。
- `confirmed=false` 被拒绝。
- `confirmed=true` 后只写入匹配项目。
- 合同额、已回款、回款状态、计划交付、备注写入正确。
- 普通用户无权导入。
- 审计日志存在。
- 禁出字段扫描通过。

## 6. 当前建议

功能可进入测试 agent 轻量验收。正式导入真实飞书表前，建议优先让你从飞书导出 Excel / CSV，再用页面的 `飞书导入` 入口先看预览差异，确认后再导入。

# 开发 Agent 最新报告：PLM-2 项目属性与经营台账 MVP

## 1. 本轮目标

本轮执行 `PLM-2：项目属性与经营台账 MVP`。

目标是在现有项目生命周期、项目权限和项目工作台基础上，补齐项目级经营台账，让项目管理员维护预算、合同金额、已回款、回款状态、计划交付时间和经营备注，并在项目启动台 / 项目工作台展示关键摘要。

本轮没有做完整财务系统，没有做合同附件、发票、收款流水或利润计算。

## 2. 改动文件列表

本轮 PLM-2 相关改动：

- `backend/delivery-app/src/main/resources/db/migration/V35__plm2_project_business_profile.sql`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/project/application/ProjectBusinessProfileApplicationService.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/project/controller/ProjectBusinessProfileController.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/dto/AssetDtos.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/repository/BimAssetRepository.java`
- `backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/asset/application/AgentApplicationService.java`
- `frontend/src/modules/data-steward/api/dataSteward.ts`
- `frontend/src/modules/data-steward/pages/AssetOverviewPage.vue`
- `frontend/src/modules/data-steward/pages/AssetProjectDetailPage.vue`
- `scripts/dev/check-plm2-project-business-profile.sh`
- `handoff/dev-agent/latest-report.md`

未修改：

- `docs/**`
- Hermes / Agent 能力
- BIM / 葛兰岱尔能力
- 对象化后台队列执行逻辑
- NAS 文件真实增删改查逻辑
- 交付标准、审核整改、交付包核心逻辑

## 3. 数据库迁移

新增 Flyway 迁移：

- `V35__plm2_project_business_profile.sql`

新增表：

- `core_project_business_profiles`

字段覆盖：

- `project_id`
- `budget_amount`
- `contract_amount`
- `received_amount`
- `payment_status`
- `expected_payment_date`
- `planned_start_date`
- `planned_delivery_date`
- `actual_delivery_date`
- `currency_code`
- `business_remark`
- `created_by / updated_by / created_at / updated_at / deleted`

回款比例没有落库，由后端按 `received_amount / contract_amount` 动态计算。

## 4. 新增接口

新增项目经营台账接口：

- `GET /api/data-steward/projects/{projectId}/business-profile`
- `PUT /api/data-steward/projects/{projectId}/business-profile`
- `GET /api/data-steward/projects/{projectId}/members-summary`

同时增强项目启动台已有接口：

- `GET /api/data-steward/assets/projects`

该接口现在在项目响应中返回：

- `businessProfile`
- `membersSummary`

用于启动台展示少量关键指标。

## 5. 权限规则

后端规则：

- 有项目访问权限的用户可以读取经营台账。
- `PROJECT_ADMIN` 可以编辑自己项目的经营台账。
- 超级管理员 `admin` 可以读取 / 编辑所有项目经营台账。
- `DELIVERY_ENGINEER` / `PROJECT_VIEWER` 只读。
- 未授权项目读取 / 更新均拒绝。
- 更新项目属性写入 `core_audit_logs`，action 为 `project.business-profile.update`。

校验规则：

- 金额不能为负。
- 已回款金额不能大于合同金额。
- 回款状态限定为 `UNSET / NOT_STARTED / PARTIAL / COMPLETED / OVERDUE`。
- 币种默认 `CNY`。

## 6. 前端展示与编辑入口

项目启动台：

- 推荐项目卡片展示：
  - 计划交付时间
  - 回款进度
- 项目列表展示：
  - 计划交付
  - 回款进度
  - 合同金额摘要
  - 项目成员数

项目工作台：

- 概览页新增 `项目属性 / 经营信息` 卡片。
- 展示合同金额、预算金额、已回款 / 回款比例、计划交付、预计回款、成员摘要、经营备注。
- 项目管理员 / 超级管理员可点击 `编辑项目属性`。
- 编辑使用弹窗，不新增一级页面。
- 普通成员只读，前端不显示可执行编辑入口；后端仍做最终权限校验。

## 7. 项目成员摘要

本批没有新增员工关系表。

成员摘要复用现有：

- `core_user_project_roles`
- `core_users`
- `core_roles`

统计：

- 成员总数
- 项目管理员数量
- 交付工程师数量
- 查看者数量

## 8. 自测结果

- 后端构建：通过
  - `cd backend && ./mvnw -pl delivery-app -am -DskipTests package`
- 前端构建：通过
  - `corepack pnpm --dir frontend build`
  - 仅保留既有 Vite chunk size warning。
- 后端健康检查：通过
  - `curl -fsS http://127.0.0.1:8080/actuator/health`
  - 返回 `{"status":"UP"}`
- PLM-2 专项脚本：通过
  - `bash scripts/dev/check-plm2-project-business-profile.sh`
  - `PASS=12 FAIL=0`
- PLM-1 项目生命周期回归：通过
  - `bash scripts/dev/check-plm1-project-lifecycle.sh`
  - `PASS=11 FAIL=0`
- M3G-8 对象优先读取回归：通过
  - `bash scripts/dev/check-m3g8-object-first-read-fallback.sh`
  - `PASS=7 FAIL=0`
- Phase2 file-access 安全回归：通过
  - `bash scripts/dev/check-phase2-batch4-file-access.sh http://localhost:8080 admin 123456 503 506`
  - `PASS=18 FAIL=0`
- `git diff --check`：通过
- `git diff --cached --check`：通过

## 9. 安全边界

本轮保持：

- 未触碰真实 NAS 文件。
- 未移动、删除、重命名、覆盖任何 NAS 原文件。
- 未读取 PDF / Office / DWG / RVT / IFC 正文。
- 未新增 parser / indexing / 向量库能力。
- 未写 Hermes memory、OpenSearch、Qdrant 或 documents/chunks。
- 响应未包含 raw NAS path、bucket、object key、`storage_uri`、SQL、raw row、token、secret。

PLM-2 专项脚本已做禁出字段扫描。

## 10. 服务状态

由于新增后端迁移和接口，本轮已重启后端服务并确认健康：

- 后端：`127.0.0.1:8080`，健康检查通过。
- 前端：`127.0.0.1:5173`，保持运行，未关闭。

## 11. 未完成事项与合并前提醒

- 本轮只做项目经营台账 MVP，不做完整财务系统。
- 项目成员只做摘要展示，不做成员列表、添加 / 移除、权限变更历史。
- 当前工作区仍存在多批历史未提交 / 未跟踪改动，包括对象化、葛兰岱尔、全局搜索和 handoff 草稿。主 agent 合并 PLM-2 前需要按文件范围隔离确认，不要把非 PLM-2 历史脏改动混入本批提交。
