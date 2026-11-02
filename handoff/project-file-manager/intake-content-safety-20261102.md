# 项目接入内容校验候选

这是新项目接入 Worker 的内容读取与扫描组件，不代表整个 Worker 已发布或正式文件验收完成。正式 NAS、MySQL、MinIO 和现行 ClamAV 配置未被这些开发测试修改。

## 接入 API

生产 Worker 必须使用 `NasGenerationContentSafetyVerifier.prepareForIntake(projectId, fileId, admittedRoot, inventoryEntry)`，返回原有不可由调用方构造的 `VerifiedContent`。无冻结参数重载仅保留供独立组件验证。调用方必须在 try-with-resources 范围内使用它；保留 `requireTarget(...)`、`requireCurrentSource()` 和一次性 `openUploadStream()`，不能绕过这些检查直接复制 NAS 内容。

新入口支持 0B、无扩展名和未知类型，大小由专用扫描器的已确认容量限制。`prepare()` 和 `prepareForRepair()` 继续采用原有大小及类型规则。`IN_SYNC` 接入仅用于幂等复核：完整 NAS SHA-256 必须与当前 `data_file_resources.checksum` 一致；缺失或不一致均拒绝。

`VerifiedContent` 新增：

- `projectIntake()`：明确本次用途。
- `allowsInSync()`：repair 或 intake 可以进入 IN_SYNC 复核；不免除当前文件 checksum 和 source binding 版本检查。StorageService 的相应准入应使用此值。
- `archiveOnly()`：附加禁止执行/嵌入原件的策略提示，仍可归档和授权下载。false 不是 SAFE 或预览许可。后续原件下载和受控派生预览必须采用各自策略。

`NasProjectContentTypeDetector` 只查看最多 8 KiB 前缀，不解包、不以扩展名拒收；所有文件仍通过完整内容扫描。intake 使用独立扫描链，不再经过移动端的文件类型白名单。

## 扫描器与运行配置

`NasIntakeScannerProperties` 注册配置，前缀为 `delivery.storage.nas-intake.scanner`。`NasIntakeClamAvScanner` 本身不注册第二个 `FieldContentSafetyScanner` Bean，避免改变现有注入关系。verifier 从专用 properties 构造扫描器快照。

默认 `qualified=false`，容量为 0；这时新接入在读取数据库或 NAS 正文之前返回 `STORAGE_CONTENT_SCANNER_UNQUALIFIED`。启用需同时提供：

- `qualification-report-sha256` 和 `qualified-daemon-version`，对应实际端点的资格报告及 daemon 版本基线。
- 正数 `max-input-bytes`；`qualified-stream-max-bytes`、`qualified-file-max-bytes`、`qualified-scan-max-bytes` 均不小于它。
- `alert-exceeds-max-qualified=true`，有真实边界测试证明超限不会被误报为 OK。

这些属性是运维确认的准入记录，**不能凭配置文字自证 daemon 的有效能力**。报告必须关联实际镜像、配置、端点、版本、能力限制及测试证据；隔离环境的报告不能原样用来批准正式端点。特别是格式解析子限制，不能仅由 StreamMaxLength 或一次正常文件扫描推断。

连接配置为 IP 字面量 `host`、`port`、connect/read/total timeout；总时限默认 120 秒，最大 600 秒。一次总时限覆盖 VERSION 查询和 INSTREAM，超时主动关闭 socket；全进程最多 4 个并发扫描，使用一个截止时间线程。调用方必须提供本地 replay 流，任意自定义阻塞 InputStream 不受 socket 关闭保证。

版本基线仍保存完整 VERSION，但实际比较严格解析后的精确引擎版本；允许正常病毒库序号/日期更新，避免日更使任务停止。引擎变更、未知 VERSION 结构、非法日期拒绝。`1.5.30` 不匹配 `1.5.3`。这不替代 daemon 配置与覆盖能力资格绑定。

扫描器只在完整发送声明字节、确认 EOF、收到完整明确的 `stream: OK` 后返回 SAFE。恶意内容拒绝；覆盖超限返回基础设施容量不足；未知、截断回复及连接异常不成功。只有覆盖范围内的成功才能进入后续发布。

严格匹配 `Heuristics.Encrypted[.*] FOUND` 时返回 `UNAVAILABLE / NAS_INTAKE_CONTENT_ENCRYPTED`；H1 转为 `STORAGE_CONTENT_SCAN_ENCRYPTED` 和明确中文原因。它是文件加密导致无法检查，不是病毒或扫描服务宕机；Worker 应作为文件级需人工处理项，不能无限基础设施重试。包含 Encrypted 字样但不匹配该固定启发式名称的恶意签名仍被拒绝为 malware。

## NAS 读取边界

`PinnedNasSourceReader.openForIntake(..., maxBytes)` 生成明确 `purpose=PROJECT_INTAKE` 请求；支持 0B 和大于 100 MiB，受服务端传入的正数上限控制。旧请求仍保留 base helper 的 10 MiB、objectification helper 的 100 MiB 上限。

目录相对 FD、O_NOFOLLOW、根/文件身份、读取前后大小与修改时间、完整 hash 及最终源复核保留。native 每次读取的 60 秒 alarm 保留；慢源超时应报告失败/重试，不能伪报成功。发布只持有扫描过且再次比对 hash 的只读 replay 描述符，随后移除临时路径。新 helper 及基础脚本必须作为一组部署并更新 SHA pin，不能只替换其中一个。

冻结入口会核对本 run 的 authority/project root F1 identity、FileStore、source locator 与库存相对路径、size、精确纳秒时间和 `nas-intake-node-v1` 身份。将这一次已验证的 `BasicFileAttributes.fileKey` 解析为 unsigned dev/ino 后交给 native，而非在读取前重新捕捉路径身份。`PROJECT_INTAKE_FROZEN` 请求沿真实目录描述符核验 authority→root→file，并核验精确纳秒时间。后续 `sourceGuard` 重新检查冻结准入，但始终使用最初的预期属性读取；目录被同名目录替换不能成为新的可信源。

冻结实现 helper SHA：base `807690dcf175d21f2c5992940b78e07160099e9da11c3eed812480a9b801ba30`；wrapper `86fb801716259ef6a36d28db2c47dc483c0a699758cf636917240dce26c1f554`。

## 已完成验证

证据根：`/Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102`。

- `intake-h1-red.log`：新增 prepareForIntake API 尚未实现时编译失败。
- `intake-h1-green.log`：组合 Maven 46/46，无失败、错误、跳过；包括原有 verifier 11、intake verifier 5、reader 5、scanner 14、MIME 11。
- native Python 8/8；真实临时文件覆盖 0B、100 MiB + 1、legacy 拒绝、大小不一致与 symlink 边界。
- H1 验证未知无扩展名、0B 空 hash 与可读描述符、100 MiB + 1 完整源复核、IN_SYNC checksum 缺失/错误拒绝、未确认扫描器在 DB/NAS 读取前拒绝。
- `intake-clamav-scanner/`：独立 JUnit、本地 TCP 假 daemon 验证总截止、写阻塞关闭、资格/版本错误、完整协议及错误分类。这不替代真实 daemon 测试。
- 引擎版本/病毒库日更策略调整后，独立 scanner JUnit 28/28 通过；证据为 `intake-clamav-scanner/runs/20261102T084127.372192Z/`。此组是更新后的专项结果，不与此前 46 项重复相加。
- 冻结身份修复后，H1 独立 JUnit 11/11（含新增6例），证据 `intake-frozen-source/runs/20261102T090245.328972Z/`；reader 独立 JUnit 9/9、native Python 11/11，证据 `intake-pinned-reader-frozen/`。包含完成库存后换项目根、换authority、同大小mtime换文件、同毫秒内纳秒变化、路径错配及0B。独立编译未写共享 Maven target。
- 加密分类新增后，scanner 独立 JUnit 36/36（`intake-clamav-scanner/runs/20261102T091050.179580Z/`），H1 独立 12/12；新增用例确认具体错误码、临时 replay 清除以及源文件保留。当前 scanner SHA 为 `e64eb3d3d6c9b9bb5287192749dae1509b3ccfcb4c4a8d6fac03a119365969a8`；下文第一轮 Java 资格记录绑定的是此前版本，更新后的真实 archive 资格另见 `http-e2e/clamav/`。

## 真实隔离 daemon 验证

`intake-clamav-qualification/` 已完成第二轮协议 5/5 与最终 Java scanner 5/5。使用独立容器、固定镜像与只读复制的定义库，配置 StreamMaxLength 220 MiB、MaxFileSize 150 MiB、MaxScanSize 300 MiB、PCREMaxFileSize 220 MiB、AlertExceedsMax yes。

0B、2051B 未知格式、104857601B 正常文件均通过，完整输入计数及 SHA 匹配。104857601B 文件末尾的良性 NDB 测试标记被检出。157286401B 超限在原始协议中得到明确 `Heuristics.Limits.Exceeded.MaxFileSize FOUND`，在 Java 150 MiB 准入门槛处预先返回 coverage exceeded、未读取正文。测试标记仅用于证明末尾扫描路径，不代表恶意样本库或所有格式结构覆盖。

最终 scanner 源 SHA：`3a98c98220496e368a05a75d0fb4177589572b198341a2da6e2834028aec42a8`。

| 证据文件 | SHA-256 |
| --- | --- |
| `protocol-result.json` | `49040fe5b905a12af4e2041ffa770b1c3ff2f81c30997fb6e3deb72e8a2d562b` |
| `java-result.json` | `852cd3920783d8cc17d1936f996a9230d95132e697da895818ee0c27ded7e2b5` |
| `clamd.conf` | `86219cc9556d0a3b81caeda09355877a8ecf273607f6b226767292709ed96f17` |
| `cleanup.json` | `7865093abfc2a44b6c9429e051281e46ada4db44ad0199e4c952efddf46179cc` |

只停止并删除了本次自建测试容器，端口已释放；正式 daemon 没有修改。报告 `formalQualified=false`，不可把有限 INSTREAM 样本证据泛化为所有格式解析器能力。正式仍默认关闭；项目→共享台账→对象化→Collab 下载的端到端验收由 main 的 Worker 集成继续完成。
