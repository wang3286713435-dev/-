# 项目文件管理器前端集成交接

日期：2026-11-02。状态：前端候选已实现并隔离验证；真实 Worker 全链路、正式发布和旧副本删除尚未验收。本文件不能作为平台已全量可用的证明。

## 用户流程与本批代码

- 当前 `/data-steward/catalog` 增加超级管理员“新增项目”：读取后端可选 NAS 项目文件夹、预检并选择有效公司员工负责人，以幂等请求创建项目和接入任务。创建成功失效项目缓存，返回清单立即看到新项目；可打开后端返回的当前项目文件页。
- `/data-steward/file-service` 直接显示各项目文件接入进度。项目集合来自可访问项目清单，因此尚未出现在旧文件覆盖统计的新项目也可显示。每页 20 个项目、一次批量请求；不在每张卡片发起轮询。
- 项目详情使用单个只读摘要。文件数百分比与字节数分开，未完成清单不推算百分比；仅服务器 `verified`/`verifiedBytes` 计为已验证。断网保留可信快照并标记过期，撤权清除；旧代次、错项目、空值回退不能覆盖已有任务。
- NAS 项目面板保留预检、暂停、恢复、取消、重试失败及历史读取；操作依赖后端能力和行版本。`PAUSING` 不能显示为已暂停。`waiting` 表示等待源文件稳定，不能当成所有排队文件数。
- 运行历史仍可读；本批不带旧 `execution-records` 诊断链，它不在 main 的窄后端基线中。

首次复用的旧初始化 UI 来源固定为 `cdc81ab5b6eb05d2c678ecb62dac4421f5633f15`，之后增加当前真实入口与进度/控制/隔离校验。没有整树移植旧候选，也没有修改后端、迁移或共享生成契约。

## 契约依赖与集成方法

main 的新候选位于 `/Users/vc/.codex/worktrees/nas-authoritative-v106-20261020/数字化交付平台`，分支 `codex/nas-project-intake-20261102`。原维护树仍保留其既有未提交安全修改；不要把旧目录名当成代码版本。

本批用固定 `bf5f982bacfe84e2db561e0ac32e18fe0844f41c` 的 `packages/platform-contracts/src/generated/nas-initialization-contracts.ts` 验证，文件 SHA256 为 `40987cb141745b5f58d5bbf82445a3e16e5565737691c98c84b7adad6fda3741`。测试把该文件复制到私有依赖夹具，不修改共享包或正式运行。main 集成前端提交后应使用真实生成包重跑检查。

新增接口：`POST projects:current`（1–50 个唯一正整数 projectId）、`GET projects/by-id/{projectId}/current`、运行 `:pause` 和 `:retry-failed`。其余沿用已确认的初始化接口和 `Idempotency-Key`。

前端的局部兼容类型允许旧响应没有新增进度字段，这时展示未知总量和禁用未授予操作，不伪造值。固定 F1 生成物的状态枚举仍只有旧六项；前端已防御兼容 `PAUSING` 和 `COMPLETED_WITH_ISSUES`，main 需在实际执行状态完成后同步 OpenAPI/生成器，不能靠前端字符串声明视为后端已经支持。

## 已执行验证与边界

证据根：`/Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102`。

- 95项针对性行为测试通过，覆盖真实缓存失效、幂等/冲突响应、权限清除、暂停/重试、文件/字节分母、零字节、分页单请求、取消与旧响应、空任务回退。最终结果见 `ui-f1-bf5f982-tests.log`。
- 显式 `vue-tsc --noEmit -p tsconfig.project-file-manager.json` 通过，见 `manager-f1-bf5f982-typecheck.log`。完整 app 类型检查存在既有错误，保留于 `ui-app-typecheck.log`；默认根 tsconfig 的 `vue-tsc --noEmit` 是空项目检查，不能作为全项目通过证据。
- Vite 全前端构建通过，见 `frontend-build-bf5f982.log`；产物只在证据目录。保留既有大 chunk 提示，没有发布或覆盖正式静态资源。
- 浏览器模拟接口7项流程检查通过，包含创建→未知总量→60% 文件与40%字节→正在暂停→立即返回新项目→对象存储菜单直接进度→普通成员无创建按钮；1440 px 与390 px截图，无横向溢出。最终报告在 `ui-final-r2/ui-result.json`，图像经过视觉复核。
- 浏览器仅访问 `127.0.0.1:18185`；所有 API 使用测试夹具，其他网络请求拦截，Vite 代理指向不可用的本机9端口。`realBackend=false, realNas=false, realMinio=false, formalWrites=0`。不得将这些测试当成真实 Worker 验收。

前面发现的创建缓存未失效、摘要空值回退、撤权继续轮询已修正；失败日志仍保留。旧诊断链移出交付后，测试总数相应减少，不把移出测试计为本批通过。

## main 必须继续完成的用户链路

1. 持久 `QUEUED` run 需要真正的自动消费者。当前准备测试明确保持共用文件表为0，没有调用存储；这只证明项目准备成功。
2. 递归枚举全部普通业务文件及目录，补齐旧18类过滤、0B和大文件限制；安全扫描不可静默跳过。后台处理不依赖浏览器打开。
3. 完整安全验证与精确对象校验后，受租约保护地发布共用文件、版本及目录。初始化 proof 或 `not-published` 私有上传回执不能证明 Collab 可见。
4. 在隔离 NAS/MySQL/MinIO 中完成新增文件夹→目录树→对象化→Collab 全文件列表及下载摘要一致的实际验证，再做故障恢复与管理控制。正式环境漂移单独核实，不能拖回旧文件逐条治理。
5. 旧副本按同目录 `minio-copy-cleanup-plan-20261102.md` 盘点精确可删版本，执行已授权批次并确认释放空间。NAS 原件、平台独有文件、当前/历史/在途引用保护；目前无实际删除数量或容量结论。
