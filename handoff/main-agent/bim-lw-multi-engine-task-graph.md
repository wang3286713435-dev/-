# BIM-LW 多引擎轻量化与可回退任务图

更新时间：2026-08-06

当前状态：`BIM-LW2 E1 离线生命周期候选通过；WORKER_OFF / NOT_RELEASED；V86 实库与 Linux 双 IFC 门禁待执行`

当前源码基线：`main@beb847d8 + codex/bim-lw2-e1-offline-20260805@e3070c68`

## 1. 已冻结裁决

- [x] 葛兰岱尔不再作为后续新任务的目标主架构，改为 `GLANDAR_LEGACY` 历史兼容通道。
- [x] 正式采用 `IFC 优先混合路线`。
- [x] 新项目逐步要求 RVT 同时提供 IFC。
- [x] 历史 RVT 在 Revit Bridge 可用前允许继续使用已有葛兰岱尔能力。
- [x] Blender 只负责缩略图、几何整理和低精度 GLB，不冒充构件级 BIM。
- [x] 所有转换产物继续写入对象存储，并通过平台受控 ticket 访问。

## 2. 员工可理解的能力分层

| 档位 | 作用 | 是否有构件数据 | 主要实现 |
| --- | --- | --- | --- |
| `THUMBNAIL` | 在模型列表提前看一张预览图 | 否 | Blender |
| `QUICK_3D` | 快速查看外形、空间关系 | 不保证 | 原生 GLB / Blender |
| `IFC_BIM` | 构件拾取、属性和空间树 | 是 | Revit Bridge + Open IFC |
| `LEGACY_BIM` | 打开历史葛兰岱尔轻量化结果 | 以历史引擎结果为准 | Glandar Legacy |

“回退”只允许落到能力相同的路线。不能把只有外形的 `QUICK_3D` 伪装成 `IFC_BIM`。

## 3. 文件路由矩阵

| 源格式 | 新主路线 | 过渡/回退 | 当前阶段 |
| --- | --- | --- | --- |
| GLB / GLTF | `NATIVE_GLTF -> QUICK_3D` | Blender 生成缩略图 | LW1A 已可用 |
| IFC | `OPEN_IFC -> IFC_BIM` | `OPEN_IFC -> Blender` 生成缩略图 | LW2 实现 |
| OBJ / FBX / STL | `BLENDER -> QUICK_3D` | 无构件级承诺 | LW1B 已可用，固定样本边界 |
| RVT | `REVIT_BRIDGE -> OPEN_IFC -> IFC_BIM` | `GLANDAR_LEGACY -> LEGACY_BIM` | LW3 实现主路线 |
| NWD / NWC | 暂无开源主路线 | `GLANDAR_LEGACY` 或明确不支持 | 不提前承诺 |
| DWG / DXF | 独立二维 CAD 预览路线 | 不并入本轮 BIM 转换 | 后续另开批次 |

## 4. 批次任务图

### BIM-LW0：引擎解耦与能力契约（已收口）

- [x] 建立 provider-neutral 的 profile、provider、能力状态和路由类型。
- [x] 新增只读 provider capability 接口。
- [x] 新增按项目文件查询 preview options 接口。
- [x] 返回推荐 pipeline、历史回退选项和能力边界。
- [x] `GLANDAR` 在新契约中只能显示为 `GLANDAR_LEGACY`。
- [x] 旧 `/lightweight-jobs`、READY Viewer 和构件能力不回归。
- [x] 不新增数据库迁移，不创建转换任务，不安装或调用新引擎。
- [x] 专项脚本、构建、安全回归和测试 agent 复验通过。
- [x] 主 agent 收口并形成独立提交 `37bd2ac`。

### BIM-LW1：原生 GLB 与 Blender 辅助预览（已拆分）

#### BIM-LW1A：通用任务台账与原生 GLB 预览（已收口）

- [x] 新增通用 conversion job / attempt 持久化，产物继续复用 `data_file_derivatives` 与 `data_preview_artifacts`。
- [x] 将任务绑定到明确的 `file_id`、`asset_uuid` 和 active object version，重复提交保持幂等。
- [x] 实现 `NATIVE_GLTF` 的 GLB 与自包含 GLTF 登记流程，不复制或改写原始对象。
- [x] 实现受项目权限保护的 artifact viewer ticket，不返回 bucket、object key 或底层路径。
- [x] 实现平台内 Three.js 原生 Viewer，支持旋转、缩放、重置和全屏。
- [x] 明确标注 `QUICK_3D` 不保证构件身份、属性或正式工程审查能力。
- [x] 使用有效小型模型完成非空画布、受控读取、幂等与跨项目拒绝验收。
- [x] 保持葛兰岱尔 READY Viewer、M3G-8 和 file-access 回归通过。
- [x] F1 可靠性门禁通过：无效 GLB 拒绝、并发幂等、旧 ticket 不能读取新对象版本。
- [x] 测试 agent 正式验收通过，产品提交为 `0d4141c`。

#### BIM-LW1B：Blender 隔离转换 Worker（已收口）

- [x] 安装并健康检查 Blender CLI；路径和开关从本机安全配置注入，不写死开发机路径。
- [x] 实现隔离后台 worker，不在 HTTP 请求线程执行 Blender。
- [x] 支持 OBJ、FBX、STL 生成低精度 GLB 与缩略图。
- [x] Blender 输入只来自平台授权对象副本，输出写 MinIO，临时工作区任务结束后清理。
- [x] 任务可重试、可失败隔离，并记录每次 attempt 的耗时和脱敏失败原因。
- [x] 前端明确显示“快速预览 / 低精度”，不显示构件级承诺。
- [x] 使用固定 CC0 OBJ / FBX / STL 样本完成端到端验收；当前真实项目没有授权样本，因此真实项目推广仍属后续边界。
- [x] 测试 agent 验收通过，产品提交为 `960c837`。

#### BIM-LW1B-F1：Worker 生命周期与隔离门禁（已收口）

- [x] 后端停止、线程中断或任务取消时，Blender 子进程必须被终止并回收。
- [x] 过期 lease 恢复时，旧 `RUNNING` attempt 必须明确关闭，不留下永久运行中的假状态。
- [x] Blender 使用 `--disable-autoexec`、任务独立工作目录和隔离的 HOME / TMPDIR。
- [x] OBJ 外部 `mtllib` 引用被拒绝，FBX 自动外部图片搜索被关闭。
- [x] 隔离测试证明转换器不能读取任务目录外的外部标记文件。
- [x] 专项脚本、构建、旧 Glandar、M3G-8 和 file-access 回归通过。
- [x] 测试 agent 正式验收通过，`PASS=24 FAIL=0`。

### M3Y：NAS 台账对账与全量对象化收口修复（LW1B 后、LW2 前）

状态：`M3Y-1 / M3Y-2A / M3Y-2B / M3Y-3 / M3Y-4 已收口；真实 518 尚未执行软退役；V49/V50/V51 尚未正式发布到 8080`。

- [x] 生成全项目只读对账报告，区分当前可读文件、历史失联台账、路径变更候选、歧义匹配和真实缺失。
- [x] M3Y-2A：香港项目生成可审核治理草案，唯一、歧义、无匹配、业务引用阻塞和不可读源阻塞分别展示；不修改历史台账。
- [x] M3Y-2B：人工确认后每批最多 100 条软停用无业务引用的旧失联重复台账，并提供回滚；不删除 NAS 文件。
- [x] NAS 巡检记录 `last_seen` / source state，连续缺失达到门槛后才进入治理池。
- [x] 对象化失败项进入失败池；即使整批全部失败，`continueOnFailure` 仍能继续下一批和下一项目。
- [x] NAS 巡检新增的有效文件经完整成功扫描证据门禁后自动进入对象化队列。
- [x] 对象化使用流式读写并支持至少 2GB 单文件；超大文件失败原因可解释、可重试。
- [x] 已对象化文件保持对象优先读取；未对象化且当前可读的文件保留受控 NAS fallback。
- [x] 输出全项目覆盖率、剩余可执行数、失败池、源缺失治理项和 checksum 覆盖率。
- [ ] 新项目初始化后使用 MySQL 逻辑目录和 MinIO 对象主存，不再要求真实 NAS 项目根目录。
- [ ] 新上传文件统一对象优先并支持 multipart 断点续传；对象存储不可用时不假成功。
- [ ] MySQL 保持单可写主库，Mac 与 NAS 各有一份经过恢复验证的备份。
- [ ] 缩略图、预览图和转换产物绑定 source object version，源版本和渲染配置未变时直接复用。
- [ ] 内网文件读取走 NAS 侧 MinIO 的受控高速链路并支持 Range，不绕行公网。
- [ ] 原 NAS 项目目录只在独立备份和联合恢复演练通过后取得退役资格；M3Y 不自动物理删除。
- [x] API 与前端不得泄露 NAS 路径、bucket、object key、storage URI、SQL、raw row、token 或 secret。
- [x] M3Y-1 至 M3Y-4 专项、M3G-8、M3X-Q、file-access、前后端构建、健康检查和 `git diff --check` 通过。

子批次顺序：`M3Y-1 -> M3Y-2A -> M3Y-2B -> M3Y-3 -> M3Y-4 -> M3Y-5 -> M3Y-6`。

硬门禁：上述任务未验收收口前，不得启动 BIM-LW2、正文解析、向量索引或 Hermes 正文问答。

### BIM-LW2：开源 IFC 构件级预览

#### 2026-08-06 离线续开发检查点

- [x] V86 本地 attempt 清理台账与 V81-V86 精确迁移历史门禁完成。
- [x] 建立跨进程稳定 launch/recovery fence，删除态不可逆，迟到 launcher
  不能与恢复删除并发。
- [x] 缺失 prelaunch 但仍有 armed/descriptor/CID 时 fail-closed。
- [x] attempt root 原子隔离到 quarantine 后复核 root/marker 身份；部分删除失败
  可在下一次恢复继续清理。
- [x] 离线聚焦测试 163/163、最终后端 `clean package`、128MB/10 万构件和
  两套无外部资源 self-test 通过。
- [ ] 一次性 MySQL 8.4 完成 `V1->V86`、`V81->V86`，两个实库测试不得跳过。
- [ ] 获得签名授权后，在 Linux rootless Podman 上使用两份 exact-source IFC
  完成真实重新生成、隔离 MinIO 发布与 Range 复读。
- [ ] 在全平台放量前增加终态 fence/JVM lock 安全压缩策略。

本检查点只证明离线实现与生命周期安全，不能替代真实 8+1 产物、正式 READY、
平台绑定或发布验收。

Main 前置窄交付已排队，当前不得抢占 M3Y Worker 热点或操作正式环境：

- [x] `ObjectificationReadPort`：只读返回已固化、已对象化、可 Range 的
  MinIO 模型源对象版本、SHA-256 和大小；禁止 NAS fallback。
- [x] 2 RVT + 2 IFC 真实 active 对象版本已通过 1 KiB Range 抽检；当前仅允许
  生成 `CANDIDATE_UNBOUND`，缺失 model/revision 绑定时不得进入 READY。
- [ ] Artifact Store 固定为 8 个业务 artifact items 加 1 份 out-of-band
  immutable manifest；READY CAS、失败清理和 model/revision 建档尚未实现。
- [ ] `ObjectificationPriorityPort`：只允许幂等提升既有对象化队列优先级；
  不复制 Worker、SQL、Repository，不抢占现有 lease。
- [ ] Core canonical BIM 权限：区分模型查看、图纸查看、轻量化申请、
  管理/重试，并携带递增 `authVersion / memberAuthVersion`。
- [ ] Flyway 与 M3Y-6 门禁：迁移号只能由 main owner 在 V60-V64 实际落库
  状态复核后分配；隔离小批开发可先行，正式扩散仍等待 M3Y-6。

来源候选：`codex/bim-lw-unified-fallback@3afc4ff5`。只允许按主线窄提交和
owner 边界同步，不整体合并候选历史，不切换正式 8080、正式数据库或 MinIO。

- [ ] 接入 IfcOpenShell 转换 worker。
- [ ] 接入 web-ifc 或等价的 IFC 属性读取层。
- [ ] 产出构件身份、空间树、属性和可加载几何。
- [ ] 验证拾取、属性、隐藏隔离、爆炸和移动端手势。
- [ ] 不写语义向量，不把 IFC 属性等同正文语义证据。

### BIM-LW3：RVT 导出桥试点

- [ ] 在有合法 Revit 授权的 Windows 工作站部署 `REVIT_BRIDGE`。
- [ ] 平台按授权任务复制 RVT 副本到工作区，不直扫 NAS。
- [ ] RVT 导出 IFC 后自动进入 `OPEN_IFC` pipeline。
- [ ] 记录 RVT、IFC、对象版本、checksum 和任务审计关系。
- [ ] 转换失败时保留明确原因，历史项目可选择 `LEGACY_BIM`。

### BIM-LW4：多引擎回退与项目推广

- [ ] 根据格式、目标档位、provider 状态自动选择 pipeline。
- [ ] 同能力 provider 失败时按顺序回退，并保留每次 attempt。
- [ ] 批量生成缩略图和轻量化产物，支持暂停、重试和失败池。
- [ ] 新任务入口不再默认提交葛兰岱尔。
- [ ] 已有葛兰岱尔 READY 模型继续可查看，未迁移前不删除历史入口。
- [ ] 连续稳定运行和覆盖率达到收口门槛后，再裁决是否停用葛兰岱尔新提交。

## 5. 全程红线

- 不直接移动、删除或覆盖 NAS / MinIO 原始模型。
- 不让转换器绕过 StorageService 和项目权限。
- 不向前端返回 NAS 路径、bucket、object key、token、secret、SQL 或 raw row。
- 不把 provider “已规划”显示成“当前可用”。
- 不把对象存储完成、几何预览完成说成模型语义理解完成。
- 不把 Blender 输出用作正式工程审查或构件数据依据。

## 6. 本轮完成定义

BIM-LW0、BIM-LW1A 与 BIM-LW1B 已满足完成定义。当前可对外描述为：平台已具备对象化 GLB / 自包含 GLTF 原生预览，以及固定许可 OBJ / FBX / STL 样本的 Blender 受控 `QUICK_3D` 转换能力。不得表述为真实项目全量推广、生产级容器沙箱或构件级 BIM；Open IFC、Revit Bridge 仍未实现。当前先执行 M3Y，LW2 保持阻塞。
