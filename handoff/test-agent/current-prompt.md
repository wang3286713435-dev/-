# 测试 Agent 当前任务：BIM-LW0-F1 极短复验

工作目录：

`/Users/vc/Documents/数字化交付平台`

本轮只关闭上一轮 P1，不重新做浏览器验收。

## 必查

1. 产品代码不得因 F1 再次修改；本轮只允许旧 8B-GD1 脚本和开发报告变化。
2. 默认当前运行环境直接执行旧回归脚本必须通过，不得要求测试 agent 临时切换 MOCK 或重启后端。
3. 当前为 GLANDAR 时，脚本不得调用 lightweight job 创建、真实上传或转换。
4. 脚本运行前后 `visualization_lightweight_jobs` 总数必须不变。
5. 测试 file resource / integration 必须清理。
6. BIM-LW0 专项、M3G-8 和 file-access 回归继续通过。

## 必跑

```bash
cd /Users/vc/Documents/数字化交付平台
bash scripts/dev/check-8b-gd1-glandar-adapter-skeleton.sh
bash scripts/dev/check-bim-lw0-multi-provider-contract.sh
bash scripts/dev/check-m3g8-object-first-read-fallback.sh
bash scripts/dev/check-phase2-batch4-file-access.sh http://127.0.0.1:8080 admin 123456 503 506
git diff --check
git diff --cached --check
```

检查脚本实现不能只是把 `engineMode` 断言放宽，也不能使用 `|| true` 或伪造 PASS。

完成后写入 `handoff/test-agent/latest-report.md`，明确上一轮 P1 是否关闭、是否出现新 P0/P1，以及是否建议收口 BIM-LW0。不要提交 commit。
