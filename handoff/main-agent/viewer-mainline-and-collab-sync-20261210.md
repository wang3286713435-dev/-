# Viewer 唯一权威主分支（`release/main-202612`）与 Collab 同步规范

- **确立日期**：2026-12-10（Asia/Shanghai）
- **唯一权威主分支**：`release/main-202612`（远端 `origin/release/main-202612`，基线标签 `viewer-v0.4.0-unified-20261210`）
- **权威干净工作树**：`/Users/vc/.zhuoyu-delivery/worktrees/collab-viewer040-baseline-20261209`

---

## 1. 分支边界说明

| 分支 / 工作树 | 状态与角色 | 维护规则 |
| :--- | :--- | :--- |
| **`release/main-202612`**（`origin/release/main-202612`） | **唯一 Viewer 统一主分支**（建立在 `work/datahub-collab-takeover-20261208@837fe623c` 之上，收口 0.4.0 核心、`share-host`、`apps/viewer-panel` 及 Collab 打包与一致校验门禁） | 后续所有 Viewer 功能改动、热修、分享宿主升级与 Collab Viewer 发布均只在此主分支演进，禁止再分叉历史分支名 |
| `main@091b03d7b` / `origin/main@beb847d88` | 2026-08 历史主干 | 保留只读，不做强推，严禁在其上继续开发 Viewer 或 Collab |
| `work/datahub-collab-takeover-20261208`（`/Users/vc/.zhuoyu-delivery/worktrees/takeover-20261208`） | DataHub × Collab 架构重构进行中工作树 | 待其完成 M1–M4 提交后，直接合入 `release/main-202612` |

---

## 2. Collab 与各端单一真源消费规则

1. **仓内单一真源**：`collaboration-frontend/`、`frontend/`、`workers/bim-fragments-worker/viewer-preview/share-host/` 与 `apps/viewer-panel/` 统一消费本分支的 `packages/bim-viewer-runtime/`（版本 `0.4.0`，工作区依赖 `file:../packages/bim-viewer-runtime`）。
2. **Collab 员工接收器仓内统一打包**：
   - 使用 `packages/bim-viewer-runtime/scripts/package-collab-receiver.mjs`（或 `npm --prefix packages/bim-viewer-runtime run package:collab-receiver -- --out-parent <dir>`），直接基于 `packages/bim-viewer-runtime/scripts/build-shared.mjs` 输出 SRI + CSP 保护的不可变 `<buildId>/` 目录与 `<buildId>.collab-receiver.json`；禁止再使用仓外或个人临时脚本打包。
3. **每次修改 Viewer 或 Collab 通道前必跑门禁**：
   - 运行同步一致校验：`node packages/bim-viewer-runtime/scripts/verify-collab-viewer-sync.mjs`
   - 运行 Viewer 运行时单测（`packages/bim-viewer-runtime`）与 Collab 前端校验（`cd collaboration-frontend && ./node_modules/.bin/vue-tsc --noEmit && ./node_modules/.bin/tsx --test "src/**/*.test.ts"`）。
4. **线上发布绑定切换红线**：
   - 仅当使用 `package-collab-receiver.mjs` 打包的新 `<buildId>/` 已实际部署到 `https://viewer.zhuoyusmart.top/employee-viewer/<buildId>/bim-viewer.html` 并完成真实浏览器验收后，才原子同步更新 `collaboration-frontend/src/lib/employee-viewer-release-input.ts` 与 `employee-viewer-release.test.ts`（注意保持 `viewer-bootstrap-channel.mjs` 与 `employee-viewer-channel.mjs` 字节一致）。

---

## 3. 给 `takeover-20261208` 维护方的合入指引

`release/main-202612` 直接以 `837fe623c`（`work/datahub-collab-takeover-20261208` 干净基线）为共同祖先，只增量变更 Viewer 相关目录（`packages/bim-viewer-runtime/`、`workers/bim-fragments-worker/viewer-preview/`、`scripts/dev/mobile-ifc-preview/`、`apps/viewer-panel/`、`handoff/main-agent/viewer-*`）：

1. 待 `takeover-20261208` 完成当前 M1–M4 本地改动提交后，执行：
   ```bash
   git fetch origin
   git merge release/main-202612
   ```
2. 若出现 `packages/bim-viewer-runtime/src/viewer-bootstrap-channel.mjs` 或 `packages/bim-viewer-runtime/package.json` 冲突，请以 `release/main-202612` 版本为准，并确保：
   - `packages/bim-viewer-runtime/src/viewer-bootstrap-channel.mjs` 与 `collaboration-frontend/src/lib/employee-viewer-channel.mjs` 保持相同 SHA-256；
   - 合入后执行 `node packages/bim-viewer-runtime/scripts/verify-collab-viewer-sync.mjs` 返回 `"result": "OK"`。
