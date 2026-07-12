# BIM-LW 多引擎轻量化与可回退任务图

更新时间：2026-07-12

当前状态：`BIM-LW1 已拆分；BIM-LW1A 进行中`

当前运行期代码基线：`main @ 8d815e0`（BIM-LW0 产品与收口记录均已纳入）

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
| GLB / GLTF | `NATIVE_GLTF -> QUICK_3D` | Blender 生成缩略图 | LW1 实现 |
| IFC | `OPEN_IFC -> IFC_BIM` | `OPEN_IFC -> Blender` 生成缩略图 | LW2 实现 |
| OBJ / FBX / STL | `BLENDER -> QUICK_3D` | 无构件级承诺 | LW1 实现 |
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

#### BIM-LW1A：通用任务台账与原生 GLB 预览（当前）

- [ ] 新增通用 conversion job / attempt 持久化，产物继续复用 `data_file_derivatives` 与 `data_preview_artifacts`。
- [ ] 将任务绑定到明确的 `file_id`、`asset_uuid` 和 active object version，重复提交保持幂等。
- [ ] 实现 `NATIVE_GLTF` 的 GLB 与自包含 GLTF 登记流程，不复制或改写原始对象。
- [ ] 实现受项目权限保护的 artifact viewer ticket，不返回 bucket、object key 或底层路径。
- [ ] 实现平台内 Three.js 原生 Viewer，支持旋转、缩放、重置和全屏。
- [ ] 明确标注 `QUICK_3D` 不保证构件身份、属性或正式工程审查能力。
- [ ] 使用有效小型模型完成非空画布、受控读取、幂等与跨项目拒绝验收。
- [ ] 保持葛兰岱尔 READY Viewer、M3G-8 和 file-access 回归通过。

#### BIM-LW1B：Blender 隔离转换 Worker（待 LW1A 收口后启动）

- [ ] 安装并健康检查 Blender CLI；路径和开关从本机安全配置注入，不写死开发机路径。
- [ ] 实现隔离后台 worker，不在 HTTP 请求线程执行 Blender。
- [ ] 支持 OBJ、FBX、STL 生成低精度 GLB 与缩略图。
- [ ] Blender 输入只来自平台授权对象副本，输出写 MinIO，临时工作区任务结束后清理。
- [ ] 任务可重试、可失败隔离，并记录每次 attempt 的耗时和脱敏失败原因。
- [ ] 前端明确显示“快速预览 / 低精度”，不显示构件级承诺。
- [ ] 至少使用一个授权真实样本和一个固定测试样本完成端到端验收。

### BIM-LW2：开源 IFC 构件级预览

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

BIM-LW0 已满足完成定义。BIM-LW1 已按用户批准拆为 LW1A / LW1B：当前只执行 LW1A；LW1A 收口前不得安装 Blender、提交 OBJ/FBX/STL 转换任务或提前开发 LW1B worker。
