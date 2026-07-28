# M3Y-5C 发布预检

日期：2026-07-28

## 发布范围

- M3Y-5C 对象主存文件管理：对象化文件支持稳定读取、预览、下载、复制、移动、重命名和回收站。
- `NAS_ONLY` 文件保持灰色兼容展示，仅允许受控下载，不阻塞已对象化文件使用。
- 文件右键和详情页移除“准备预览产物状态”“补 checksum”“询问 Hermes 归属建议”等技术入口。
- checksum 仍作为后台完整性与去重能力保留；预览产物仍由正式预览流程自动准备；Hermes 文件归属能力暂不上线。
- NAS 继续作为备份保留，至少连续稳定运行两个月后才重新评估退役，当前发布不移动、不删除、不改名、不覆盖 NAS 文件。

## 候选指纹

- main：`ce4e31198e709dfec7efe0164f39a91261d0c441`
- M3Y-5C 后端候选基线：`76c04a205a7f77fdc539a39ce2f2bbe3f1b814ea`
- 后端候选 JAR SHA-256：`75c7a5fa50d1a9da37a562d92ee199836a5b828449ba704fdc87c699c9242a41`
- 前端候选归档 SHA-256：`eaa4dac8d3fa861a4397488c97cd1eff21af48bea968dc1a2f01df798ea9e909`
- 前端构建文件树 SHA-256：`6344d36d85a5900147503e2c51d3b638a4ccfc26e42bc907024c10bf58c2055d`
- 候选目录：`/Users/vc/.zhuoyu-delivery/releases/m3y5c-object-primary-ce4e3119-preflight`

## 已完成门禁

- 前端 `pnpm run typecheck`：通过。
- 前端 `pnpm run build`：通过，仅保留既有 Vite chunk warning。
- M3Y-5C 隔离对象主存专项：`PASS=32 FAIL=0`。
- INT-BE 隔离统一后端：`PASS=34 FAIL=0`。
- PLM-1：`PASS=11 FAIL=0`。
- file-access：`PASS=18 FAIL=0`。
- V71 fresh 迁移与 V70 到 V71 隔离升级：通过。
- 候选端口、隔离 schema 和临时对象存储已清理。

## 正式基线

- 正式 `8080`：健康 `UP`，由 LaunchAgent 托管。
- 正式 PID：`83328`。
- 正式 JAR SHA-256：`4ef5263f9feb82d0c3ce4fff0cfa9455103c7bbf46628bf10ddbc5abf2b2bb45`。
- 正式 Flyway：`V61`。
- 本次预检没有重启 `8080`，没有修改正式数据库、MinIO、NAS 或 Worker 队列。

## 迁移裁决

当前 main 的最新迁移是 `V71`。正式库从 `V61` 升级时会同时执行：

- `V65`：共享超级管理员授权；
- `V66`：DataHub 全局项目角色模板；
- `V67-V70`：BIM-LW V2 持久化与发布准备底座；
- `V71`：M3Y-5C 对象主存文件管理。

因此当前状态为：**发布候选可复核，暂不直接切正式环境**。不能把“发布 M3Y-5C”误描述成只执行 V71，也不能通过删除或跳过已提交迁移来规避 V65-V70。

## 正式切换步骤

1. 只读记录正式 PID、JAR、SHA-256、Flyway、Autopilot 和对象覆盖率。
2. 备份当前正式 JAR、LaunchAgent、前端静态包及 Flyway/schema 基线。
3. 暂停 Autopilot 入队，在正式库克隆上完整演练 `V61 -> V71` 并复跑双端回归。
4. 受控切换统一后端，验证 DataHub、Collab、移动上传、对象化 Worker 和文件访问。
5. 原子替换 DataHub 前端，验证文件右键、详情、预览、下载、复制、移动、重命名和回收站。
6. 恢复 Autopilot，确认心跳和队列续跑；任何 P0/P1 立即恢复旧前端、旧 JAR 和 LaunchAgent。

## 发布结论

- 候选准备：`GO`。
- 正式切换：`HOLD`，等待对 `V65-V70 + V71` 联合发布范围完成最终确认和正式克隆演练。
- 本清单不代表正式发布完成，也不代表 NAS 可以删除。
