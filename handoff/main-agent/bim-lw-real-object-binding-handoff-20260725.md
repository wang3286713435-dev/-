# BIM-LW 真实对象取件与候选绑定交接

日期：2026-07-25

状态：`ObjectificationReadPort 已实现并通过隔离验证；Artifact Store / READY CAS 尚未实现`

基线：`main@0662ad5f355e21d518b985d6b8de2c9d64faf1cd`

## 1. 本次完成范围

主中台新增只读 `ObjectificationReadPort`，允许 BIM-LW 候选转换器按以下固定
四元组读取已经对象化的不可变源版本：

```text
projectId + fileId + sourceObjectVersionId + sourceChecksum
```

依赖方向固定为：

```text
visualization candidate
  -> data-steward:ObjectificationReadPort
  -> active object version ledger
  -> NAS 侧 MinIO Range
```

该端口：

- 只接受 active、`OBJECT_STORED`、迁移完成且真实对象大小一致的 MinIO 版本。
- 每次读取都重新核对项目、文件、对象版本、SHA-256 和对象实际大小。
- Range 直接下推到 MinIO `offset/length`，单次最多 64 MiB。
- 不返回 NAS 路径、bucket、object key、storage URI 或永久签名地址。
- 不允许 NAS fallback，不写修复状态，不创建对象化任务，不抢占现有 Worker lease。
- 对象缺失、版本失活、checksum 不一致、范围越界或 provider 不兼容时 fail-closed。

本批没有实现 `ObjectificationPriorityPort`，也没有复制
`StorageObjectificationQueueWorker`、SQL 或 Repository。

## 2. 已验证的真实源对象

本次仅只读抽检 2 个 RVT 与 2 个 IFC，未读取 NAS_ONLY，未修改正式数据库或
正式 MinIO。

| projectId | fileId | modelId | revisionId | sourceObjectVersionId | format | source MIME | sizeBytes | SHA-256 |
| --- | --- | --- | --- | --- | --- | --- | ---: | --- |
| 503 | 3846 | 46 | 缺失 | 3026 | RVT | `application/octet-stream` | 87,003,136 | `422d0da9224a1dd5a327e3e4cdb80640e5437025ce039df80cfbc646aa362971` |
| 503 | 1237 | 缺失 | 缺失 | 5720 | RVT | `application/octet-stream` | 15,101,952 | `39c84fb2254ae659fd5d2c2c6b5e31b0b2aada97b90c258fda991b7cd61a6702` |
| 505 | 18497 | 缺失 | 缺失 | 11458 | IFC | `application/octet-stream` | 34,639,036 | `77d1872ecc1def057afc3c73e873d65eb8429d8b64b272fa96094cbb3dc3acf1` |
| 505 | 18498 | 缺失 | 缺失 | 11459 | IFC | `application/octet-stream` | 35,589,609 | `c6a4ead6127e60df880434907865dda11441e03565645f0f9c9d3e99d1e25de9` |

四个对象均通过：

- active object version 与台账 SHA-256、大小核对。
- MinIO 头部 1 KiB 的真实 Range 读取。
- IFC `ISO-10303-21` 文件头验证。

这批历史对象的 MIME 都是通用二进制类型。候选 Worker 可接受固定源格式为
`RVT / IFC` 且 MIME 为 `application/octet-stream` 的记录，但必须继续绑定台账
SHA-256、size，并在转换前做格式文件头复核；不能仅凭扩展名或通用 MIME 放行。
未来新对象写入更精确 MIME 后可以扩展 allowlist，但不能改变本批固定身份。

这些记录只是固定的真实源对象夹具，不是完整的正式模型身份。禁止用 `fileId`
冒充 `modelId`，禁止用 `sourceObjectVersionId` 冒充 `revisionId`。BIM-LW 可以
使用它们生成 `CANDIDATE_UNBOUND` 产物，但在平台建立正式 model/revision 绑定前，
不得进入 READY。

## 3. 一次性取件契约

后续供 Windows Bridge 或 Open IFC Worker 使用的 transfer session 必须为短时
opaque token，并绑定：

- `consumerId` 或 conversion attempt。
- `projectId`、`modelId`、`revisionId`、`fileId`。
- `sourceObjectVersionId`、`sourceChecksum`、`sourceSizeBytes`、`sourceFormat`。
- `action=MODEL_SOURCE_READ`、`expiresAt`、`maxRangeBytes`。

一个 session 在有效期内可执行多个有界 Range 请求，便于大模型分段读取。每次
Range 都必须重新核对 token 绑定的固定四元组；过期、消费方错配、源版本失活或
checksum 变化立即拒绝。session 不得包含或换取永久对象地址。

当前提交只提供内部只读取件端口，尚未开放 HTTP transfer session。候选分支可在
同一统一 JAR 内直接依赖该端口；跨工作站取件仍需 main-owned 的短时 session
Controller 后续窄批次。

## 4. Artifact Store 固定口径

`BIM_VIEW` 是 **8 个业务 artifact items + 1 份 out-of-band immutable
manifest**，不是 9 个 artifact items。

八项固定为：

1. `FRAGMENTS_MODEL`
2. `PROPERTIES`
3. `RELATIONS`
4. `COMPONENT_INDEX`
5. `MODEL_METADATA`
6. `QUALITY_REPORT`
7. `THUMBNAIL_IMAGE`
8. `PREVIEW_IMAGE`

manifest 仅封装整包 checksum、总大小和 8 项 slot 清单，不作为 artifact item、
slot 或普通产物行入库。

每个 artifact item 的上传会话必须绑定 conversion job、attempt、fence token、
slot、MIME、最大字节数、声明 checksum 和声明 size。上传后必须执行真实对象
`stat`、重新计算 SHA-256 和精确 size 校验，全部通过后才进入候选 `AVAILABLE`。

READY CAS 必须同时比较：

- 预期 job / attempt / fence token。
- `projectId / modelId / revisionId`。
- `sourceObjectVersionId / sourceChecksum`。
- 旧 READY 指针。
- 8 项精确集合与 out-of-band manifest。

CAS 失败时旧 READY 保持不变；失败候选进入 `FAILED/CLEANUP_PENDING`，只清理该
候选 run 的精确对象前缀。

现有 derivative / preview 表和完成逻辑不足以安全表达上述不变量。本批没有新增
Flyway、Artifact Store 或 READY CAS。迁移号必须在实施前由 main owner 重新核对
实际最高版本与并行占用后分配。

## 5. 构件身份策略

RVT 映射沿用 `REVIT_UNIQUE_ID`。IFC-only 构件的正式稳定键固定为：

```text
(modelId, sourceSystem=IFC_GLOBAL_ID, sourceStableId=ifcGlobalId)
```

平台数据库为该键签发并持久化 `componentUuid`。Worker 不得自行生成不稳定 UUID，
也不得改写 IFC GlobalId。并发写入由唯一约束仲裁，冲突方读取既有 winner。

缺少 GlobalId、同一模型内重复 GlobalId 或无法一对一映射时，状态只能是
`UNMAPPED` 或 `AMBIGUOUS`，并阻断 READY，不能用文件内序号、几何 hash 或名称
伪造正式构件身份。

## 6. 验证结果

- `ObjectificationReadPortTest`：4/4。
- `ObjectificationReadPortRealSourceIntegrationTest`：1/1，覆盖 2 RVT + 2 IFC。
- `delivery-data-steward` reactor：全部通过，真实对象测试默认跳过。
- 专项脚本：`PASS=8 FAIL=0`。
- 统一 JAR 在 `18184 + 隔离 schema` 健康启动。
- 候选端口、隔离 schema、受限账号和临时目录已清理。
- 正式 8080 PID/JAR/SHA-256、正式 Flyway 和正式 MinIO 配置指纹前后不变。

## 7. GO / NO-GO

**GO：**

- BIM-LW 候选 Worker 可消费本提交的固定对象 Range 端口。
- 可使用上述真实对象生成隔离的 `CANDIDATE_UNBOUND` 几何包。
- 候选产物只能写入独立 run 前缀，不改变正式 READY。

**NO-GO：**

- 不允许正式 Artifact Store 发布或 READY CAS。
- 不允许伪造缺失的 model/revision 绑定。
- 不允许替换对象化 Worker、写正式数据库或切换正式 8080。
- 不允许宣称 Open IFC / Revit Bridge 已在平台正式上线。

正式 READY 绑定仍依赖：main-owned model/revision 建档、8 项 Artifact Store、
out-of-band manifest、READY CAS 和相应隔离迁移门禁。正式规模化扩散继续等待
M3Y-6 数据底座收口。
