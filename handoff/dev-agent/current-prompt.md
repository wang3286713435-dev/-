# 开发 Agent 当前任务：BIM-LW0-F1 旧葛兰岱尔回归脚本环境适配

工作目录：

`/Users/vc/Documents/数字化交付平台`

上一轮 BIM-LW0 产品契约已通过，但测试 agent 发现 1 个 P1：

`scripts/dev/check-8b-gd1-glandar-adapter-skeleton.sh` 将 `engineMode=MOCK` 写死，当前后端运行在 `GLANDAR` 配置时失败。

本轮只修测试脚本和开发报告，不改产品代码。

## 一、根因与安全要求

旧脚本不仅查询状态，还会调用 `POST .../lightweight-jobs`。不能简单把断言放宽成 `MOCK 或 GLANDAR`，因为当 GLANDAR 配置完整并恢复在线时，这可能真的提交测试模型。

脚本必须区分：

### MOCK 模式

- 保留旧安全骨架验证。
- 可调用 skeleton create/detail/ticket。
- 必须继续断言没有真实上传、转换、Viewer ticket 或模型正文读取。

### GLANDAR 模式

- 只调用 `lightweight-status` 和 `lightweight-plan` 等只读准备接口。
- 不得调用任何创建轻量化任务、提交文件、强制转换或 Viewer ticket 写审计入口。
- 对新建的测试 integration，断言 `viewerAvailable=false`、`taskCreated=false`、`realConversionExecuted=false`；允许配置状态按当前环境真实返回。
- 明确输出“GLANDAR 环境采用只读兼容分支，未提交测试模型”。

两种模式都要：

- 运行前后比较 `visualization_lightweight_jobs` 总数，必须不变。
- 清理测试 file resource 和 model integration。
- 不修改、暂停或覆盖本机 `BIM_ENGINE_PROVIDER` / GLANDAR 配置。
- 不要求 Station 在线，不通过临时重启后端制造 MOCK 环境。

## 二、允许修改

- `scripts/dev/check-8b-gd1-glandar-adapter-skeleton.sh`
- `handoff/dev-agent/latest-report.md`

禁止修改：

- BIM-LW0 新增的 Java 产品代码。
- `frontend/**`、数据库迁移、`docs/**`。
- 葛兰岱尔配置、NAS、MinIO、StorageService、Hermes、权限或 Viewer。
- 无关未跟踪 Hermes 文档。

## 三、实现要求

1. 脚本从 `lightweight-status` 响应识别当前 `engineMode`。
2. 仅接受 `MOCK` 或 `GLANDAR`；其他值失败。
3. `MOCK` 分支保留原 skeleton 断言。
4. `GLANDAR` 分支不执行原第 5 段 job create/detail/ticket 调用。
5. 两个分支都验证 status/plan 响应禁出字段。
6. 加入任务总数前后断言，防止脚本在任一环境留下 lightweight job。
7. 保持原 OpenAPI、权限、清理和 PASS/FAIL 汇总。
8. 不用 `|| true`、硬编码 PASS 或临时修改环境变量掩盖失败。

## 四、必跑

```bash
cd /Users/vc/Documents/数字化交付平台
bash scripts/dev/check-8b-gd1-glandar-adapter-skeleton.sh
bash scripts/dev/check-bim-lw0-multi-provider-contract.sh
bash scripts/dev/check-m3g8-object-first-read-fallback.sh
bash scripts/dev/check-phase2-batch4-file-access.sh http://127.0.0.1:8080 admin 123456 503 506
git diff --check
git diff --cached --check
```

完成后更新 `handoff/dev-agent/latest-report.md`，说明两个模式分别执行了哪些步骤、为何 GLANDAR 分支不会提交真实任务，以及任务数前后值。不要提交 commit。
