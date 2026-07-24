# M3Y-5A2：动态 NAS 来源兼容与严格对象主存

更新时间：2026-07-23

状态：`隔离候选和主 agent 门禁通过，待测试 agent 复验及受控正式发布`

## 一、批次定位

本批解决员工继续在 NAS 中新增、移动、改名或修改文件时，平台因路径变化产生失联台账、重复资产和对象化中断的问题。

本批固定口径：

- NAS 是过渡期动态来源和历史副本，不再是用户侧文件读取链路。
- MinIO active object version 是平台正式文件本体。
- MySQL 保存稳定 `assetUuid`、逻辑目录、版本、权限、业务关系和 NAS 来源绑定。
- `NAS_ONLY` 允许进入台账和文件列表，但必须显示为“未对象化”，不得预览、下载、打开、提交轻量化或读取正文。
- 只有 active object version 存在且对象真实可读的文件才允许创建 file-access、预览、下载或转换票据。
- 平台重命名、移动、回收站和恢复只修改 MySQL 逻辑关系，不修改原 NAS 文件。

## 二、前置门禁

1. M3Y-4R 必须完成正式 100 至 200 文件灰度，并连续观察至少一小时无 P0/P1。
2. 不覆盖当前 M3Y-4R 的发布记录、验收报告和次日复查基线。
3. `V52-V54` 属于小程序，`V55` 属于 M3Y-5A，`V56-V58` 属于协同共享底座，`V59` 已预留给小程序最小上线加固；本批迁移必须从主线当时的下一个空闲版本起分配，不得占用 V59。
4. 全部产品验证只能运行于 `18184 + 隔离数据库 + 一次性 MinIO + /tmp`；未经主 agent 单独批准，不替换正式 `8080`，不推进正式数据库。

## 三、核心设计

### 1. 业务资产与 NAS 来源绑定分离

新增独立来源绑定模型，名称按实际代码风格确定，建议为 `data_file_source_bindings`。至少记录：

- `file_id / asset_uuid / project_id / mapping_id`
- `source_provider`
- 仅后端可读的当前 source locator
- `source_path_digest`
- 可用时的 NAS/SMB file key
- `size_bytes / source_mtime / quick_fingerprint / checksum`
- `source_state / authority_mode`
- `first_seen_at / last_seen_at / missing_count`
- `row_version / created_at / updated_at`

`data_file_resources.storage_key` 不再承担稳定文件身份。历史字段保持兼容，但新的匹配、扫描和对象化流程以来源绑定为准。

### 2. 路径变化判定

匹配优先级固定为：

1. 同一 mapping 下稳定 file key 唯一匹配；
2. 完整 checksum + size 唯一匹配；
3. quick fingerprint 只生成候选，不自动合并；
4. 文件名、路径或“同名同大小”不得单独作为自动合并依据。

判定规则：

- 旧路径消失、新路径出现且强证据唯一：更新来源绑定，保留原 `file_id / assetUuid / active object version`。
- 旧路径和新路径同时存在：按复制处理；允许建立两个逻辑文件，但对象内容可按 checksum 去重。
- 证据不唯一：进入治理池，不自动改绑。
- NAS 路径变化不得自动修改平台逻辑目录、工程树、交付挂接或文件归属。

### 3. 内容变化与稳定快照

- 文件至少经过两个间隔观察点，`size + mtime` 均不再变化后才能进入对象化。
- 入队时保存 source snapshot；上传完成后再次比较 source snapshot。
- 上传期间源文件变化时，本次 attempt 失败为可重试状态，临时对象不得发布为 active version。
- 同一路径内容变化应创建新 object version，旧版本保留，不覆盖原对象。
- 已发生平台侧内容更新的资产进入 `PLATFORM_PRIMARY`；后续 NAS 内容变化只生成外部版本候选，不得静默覆盖平台 active version。

### 4. 严格对象访问

- `NAS_ONLY`：台账可见，操作状态为“未对象化”，所有用户侧打开/预览/下载/转换票据返回业务错误 `FILE_NOT_OBJECTIFIED`。
- `OBJECT_STORED`：创建票据前校验 active object version 与对象真实存在性；校验失败返回 `OBJECT_BODY_UNAVAILABLE` 并进入修复队列。
- 不允许用户请求隐式回退读取 NAS。
- NAS 读取只允许扫描和对象化 worker 使用，并继续接受项目范围、来源状态和审计约束。
- 对浏览器不可原生预览的对象化文件，“可打开”至少表示受控读取/下载成立；不得把“可下载”宣传成已具备正文或 BIM 预览。

### 5. 全量对象化调度

后台队列保持 24 小时运行，优先级建议：

1. 用户刚请求但仍为 `NAS_ONLY` 的可读文件；
2. 模型文件；
3. DWG / PDF 等后续预览或解析需要的文件；
4. 最近新增或变化文件；
5. 其他历史文件。

要求：

- 单文件失败进入失败池，不阻断同批和下一项目。
- NAS 映射断挂时项目熔断，但其他可用项目继续。
- MinIO 不可用时不创建假 active version。
- 已有 active object version 且对象可读时幂等跳过。
- DB 显示 `OBJECT_STORED` 但对象缺失时不得计入覆盖率，必须进入对象修复队列。
- 覆盖率分母明确区分：可对象化、源不可读、源确认缺失、治理歧义、已软退役。

## 四、接口和前端口径

- 文件列表继续展示 `NAS_ONLY / OBJECT_STORED / OBJECT_REPAIR_REQUIRED` 等业务状态。
- `NAS_ONLY` 行不显示可用的打开、预览、下载或轻量化操作。
- 不增加大段说明，只使用状态标签和必要的禁用提示。
- 超级管理员可在对象存储控制台看到：全局覆盖率、当前项目、吞吐量、预计完成时间、失败池、源阻断和对象修复项。
- API 和前端不得返回真实 NAS 路径、source locator、bucket、object key、storage URI、SQL、raw row、token 或 secret。

## 五、验收场景

1. 对象化文件在 NAS 中改名后，`assetUuid`、fileId、active object version 和平台逻辑目录不变，仍可打开。
2. 对象化文件在 NAS 中移动后只更新来源绑定，不新增重复资产。
3. NAS 中复制同一文件时按复制处理，逻辑记录独立，对象本体可去重。
4. NAS 新增文件先显示 `NAS_ONLY / 未对象化`，无法打开；后台对象化后切换为 `OBJECT_STORED` 并可受控打开。
5. NAS 文件内容变化且稳定后生成新 active object version，旧 ticket 不得读取新版本。
6. 上传期间 NAS 文件继续变化时不发布半成品对象。
7. NAS 原文件删除或映射断挂时，已有 MinIO 对象仍可打开，平台不会删除对象和业务关系。
8. `NAS_ONLY` 的 file-access、下载、预览、转换和轻量化入口均被后端拒绝，不能只靠前端隐藏。
9. `OBJECT_STORED` 只有在对象真实存在并通过最小 Range 读取后才计为可打开。
10. 一个项目失败池或断挂不会停止其他项目对象化。
11. 全过程不移动、删除、覆盖或改名真实 NAS 文件。
12. M3Y-5A、M3Y-4、M3Y-3、M3Y-2B、M3G-8、M3X-Q、file-access 和协同共享回归通过。

建议新增专项脚本：

`scripts/dev/check-m3y5a2-dynamic-nas-source-objectification.sh`

## 六、完成定义

本批完成不等于全平台已经 100% 对象化。完成定义是：

- 路径变化不再破坏资产身份；
- NAS_ONLY 不再通过用户链路直接读取；
- 所有声明为 OBJECT_STORED 的文件都能从 MinIO 真实读取；
- 后台可在员工继续使用 NAS 的情况下持续吸收新增、移动和修改；
- 平台操作只作用于对象主存和逻辑目录；
- 全量对象化具备可持续运行、失败隔离和可信覆盖率。

之后继续执行 M3Y-5B multipart、M3Y-5C 历史逻辑目录切换和 M3Y-6 备份恢复及 NAS 退役门禁。
