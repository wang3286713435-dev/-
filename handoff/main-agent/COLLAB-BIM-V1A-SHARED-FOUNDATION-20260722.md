# COLLAB-BIM-V1A 共享底座收口报告

## 结论

COLLAB-BIM-V1A 共享底座已在 `main@83696be629f287b473737673ac7c990190953b50` 完成。

已关闭 `SHARED-REV -> SHARED-OBJECT-BIND`，并行完成 `SHARED-BIZ`、`SHARED-TREE`；`FOUNDATION-GATE` 通过后，已完成 `SHARED-UPLOAD`、`SHARED-VIEWER`、`SHARED-ACCESS`。

这只是隔离候选验证，不是正式发布。正式 `8080`、正式数据库和两端静态站点均未切换。

## V55 窄提交

允许协同分支从 `1589f4ef1f05f7a325616ebfabd4ea57d3de0f6d` 摘取：

- `28ebaa65d61e0891d95d55896bb20f4afe44a0e1`
- 只新增 `V55__m3y5a_object_primary_logical_directory.sql`
- 文件 blob 与 main 的 V55 完全一致
- 不包含 M3Y-5A 的 Java、前端、脚本或其他宽改动
- `CollaborationBimV1AMigrationContractTest` 4/4 PASS

`窄提交` 可以理解为“只携带协同分支必需的一块拼图”，避免为了一份迁移文件把整批 M3Y-5A 代码一起带入。

## 协同同步白名单

协同分支只允许按依赖顺序摘取下列提交：

| 能力 | 允许同步的 SHA |
|---|---|
| V55 前置迁移 | `28ebaa65d61e0891d95d55896bb20f4afe44a0e1` |
| V56-V58 协同迁移 | `54ad0362` |
| 共享契约与 Gateway | `1e78c289` |
| 文件版本账本与对象绑定 | `08b91a08559c4ae623230e38bb060f3c77aa9bd7` |
| 工程树共享门面 | `224c9d4691f838464dbb15c2f8b4af9e7a7c9157` |
| 固定版本内容读取 | `956725172490e0e8ff1ef99334430560650d6254` |
| 经营数据 rowVersion | `cb31c0f03959806d19fd2dceecdb29c5ee76d4a6` |
| 暂存上传与原子 finalize | `962313a516e6ab86f3c9c63976212e16dabcce81` |
| Viewer 绑定 source revision | `f757ec0f2510f868a611e2d6e10828f914edc83e` |
| V57 历史 READY Viewer 兼容修正 | `83696be629f287b473737673ac7c990190953b50` |

`83696be6` 修正了 V57 对历史模型的误回填：模型文件不再被 catalog 元数据自动伪造为 V1，既有葛兰岱尔 READY 模型继续按 legacy 契约读取。

## 隔离验证

- Viewer/shared module clean test：PASS
- 统一 Maven reactor：402 tests，0 failures，0 errors，2 environment skips
- `18184` 全新空库从零迁移到 V58：`PASS=13 FAIL=0`
- `18184` 正式结构隔离快照双端 smoke：`PASS=34 FAIL=0`
- 共享底座不变量与跨项目负向门禁：`PASS=14 FAIL=0`
- 候选清理：`PASS=4 FAIL=0`
- 正式 `8080` PID/JAR/SHA 未变，正式库仍为 `V51`
- `18184`、隔离 schema、临时账号和候选夹具均已清理

## 后续边界

协同分支同步白名单后，可继续 `COLLAB-FACADE`、`COLLAB-UPLOAD`、`COLLAB-ASSET-TICKET`，再进入 `COLLAB-MODEL`。

协同代码仍不得直连 MinIO、MySQL raw row 或 Viewer 底层库；必须通过上述共享门面完成项目权限、版本冻结、对象绑定和访问审计。
