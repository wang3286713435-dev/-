# 测试 Agent 最新报告：BIM-LW1A 通用任务台账与原生 GLB 预览验收

## 1. 测试结论

结论：通过。

未发现 P0 / P1。BIM-LW1A 已完成并通过“对象存储源文件 -> NATIVE_GLTF job -> attempt -> derivative / preview artifact -> artifact ticket -> Three.js Viewer”的真实最小闭环，建议主 agent 进入 BIM-LW1A 收口判断。

本结论只证明原生 GLB / 自包含 GLTF 的 `QUICK_3D` 能力。Blender、Open IFC / IfcOpenShell / web-ifc、Revit Bridge、OBJ / FBX / STL 转换仍未实现，不得表述为可用。

## 2. 构建与健康检查

执行：

```bash
./backend/mvnw -f backend/pom.xml -pl delivery-app -am -DskipTests package
corepack pnpm --dir frontend build
curl -fsS http://127.0.0.1:8080/actuator/health
```

结果：

- 后端构建：PASS。
- 前端构建：PASS，仅有既有 Vite chunk size warning。
- 后端健康检查：PASS，返回 `{"status":"UP"}`。
- 后端 `8080`、前端 `5173` 均保持监听。

## 3. BIM-LW1A 专项结果

执行：

```bash
bash scripts/dev/check-bim-lw1a-native-gltf-preview.sh
```

结果：`PASS=25 FAIL=0`。

核心闭环证据：

- 使用项目自制、CC0-1.0 的 752-byte 最小 GLB fixture。
- fixture 经平台受控上传进入对象存储，隔离 NAS 根目录未生成模型本体。
- 有效 GLB 创建 READY job、成功 attempt、QUICK_3D derivative 和 AVAILABLE artifact。
- job、attempt、derivative、artifact 均追溯到同一 active object version。
- opaque artifact ticket 返回的 GLB 字节与源 fixture 完全一致。
- 原对象 size / checksum 与对象版本数未变化，没有复制或改写源对象。
- 葛兰岱尔任务数保持不变，没有创建新的 legacy 转换任务。

## 4. F1 可靠性门禁

### 无效 GLB header

- 错误 magic、错误 version、错误 declared length 均返回 `GLB_INVALID`。
- 数据库结果为 `3 jobs FAILED / 3 attempts FAILED / 0 AVAILABLE artifacts`。
- 失败消息通过禁出字段扫描。

### 并发幂等

- 两个并发相同 POST 均返回 HTTP 200。
- 两个响应指向同一 job 与 artifact，其中至少一个明确 `reused=true`。
- 数据库最终仅有 `1 job / 1 attempt / 1 active QUICK_3D artifact`。
- 未出现唯一键 500。

### ticket 与对象版本隔离

- ticket 绑定 user、project、file、artifact、conversion job、`VIEW` action、traceId 和 expiry。
- ticket 有效期为 5 分钟；服务端存在实际过期时间判断和过期状态更新。
- 非 `VIEW` action ticket 被 HTTP 403 / `NATIVE_PREVIEW_TICKET_INVALID` 拒绝。
- artifact 更新到 v2 后，v1 旧 ticket 被 HTTP 403 拒绝。
- v2 新 ticket 返回内容与 v2 fixture 完全一致。

## 5. 真实 Viewer 证据

专项脚本在浏览器中真实加载 Three.js Viewer，并读取 WebGL canvas 像素：

- canvas 颜色数量和非背景像素均超过非空白阈值。
- 桌面 1440x900：模型可见，旋转、缩放、重置视角、全屏进入/退出通过。
- 手机 390x844：画布高度正常，触控改变相机位置，无横向溢出。
- Viewer 明确显示 `QUICK_3D · NATIVE_GLTF`。
- 页面明确说明“不提供构件属性、构件树或正式工程审查结论”。

截图：`tmp/bim-lw1a-native-viewer.png`，1440x900。人工查看确认蓝色三角模型可见，画布非空白，工具栏与能力边界文案正常。

## 6. 权限与安全

已验证：

- 未登录创建任务被 401 拒绝。
- 项目查看者不能创建 conversion job。
- 未 `confirmed=true` 的任务请求被拒绝。
- 跨项目 fileId 和跨项目 artifact ticket 被拒绝。
- 合法查看者可申请短时 Viewer ticket。
- NAS_ONLY、对象不可读、外部依赖 GLTF 均返回明确业务错误。
- 响应、响应头、页面和数据库失败消息未暴露 NAS 路径、bucket、object key、storage URI、MinIO endpoint、token、secret、SQL 或 raw row。
- 未移动、删除、重命名或覆盖真实 NAS / MinIO 原始文件。

## 7. Flyway 验证

- 当前数据库：`V43__bim_lw1a_native_preview_jobs.sql` 已成功应用，`success=1`。
- 临时干净数据库：从零迁移到 V43 成功。
- 干净库确认新增 3 张表：conversion jobs、attempts、artifact tickets。
- 干净库确认 derivative / preview artifact 共新增 4 个追踪字段。
- 临时干净数据库验证完成后已删除。
- 未发现 V44；V43 工作树相对暂存内容无二次修改。

## 8. 历史回归

执行结果：

- `check-bim-lw0-multi-provider-contract.sh`：`PASS=9 FAIL=0`。
- `check-8b-gd1-glandar-adapter-skeleton.sh`：`PASS=14 FAIL=0`，任务数 `36 -> 36`。
- `check-m3g8-object-first-read-fallback.sh`：`PASS=7 FAIL=0`。
- `check-phase2-batch4-file-access.sh ... 503 506`：`PASS=18 FAIL=0`。
- `git diff --check`：PASS。
- `git diff --cached --check`：PASS。

葛兰岱尔 READY / legacy 契约、对象优先读取和既有 file-access 未回归。

## 9. Git 范围与测试清理

- V43、原生预览后端、原生 Viewer 页面/组件及 LW1A 专项脚本均已纳入 Git 暂存范围，不存在运行期 `??` 文件。
- 未发现 `docs/**`、Hermes、语义索引、工程主数据或下载链路改动。
- 唯一无关未跟踪项为 `handoff/main-agent/平台侧Hermes智能体适配研发文档.md`，未纳入本批。
- 专项结束后，活跃 BIM-LW1A 测试项目、文件、job、attempt、artifact、ticket 数量均为 0。
- 隔离 NAS 根目录和本地临时 fixture 已清理。
- 为避免测试脚本越权物理删除外部对象，唯一测试前缀下的 MinIO fixture 对象可能保留；它们不属于真实项目，业务台账已失效，建议后续通过测试桶生命周期策略统一回收。

## 10. P0 / P1 / P2

P0：无。

P1：无。

P2：

- 既有 Vite chunk size warning，Three.js 独立 chunk 约 725 KB。
- 隔离测试 MinIO 对象可能按唯一前缀保留，建议配置测试桶生命周期清理；当前未污染真实项目业务台账，也未触碰真实原始模型。

## 11. 收口建议

建议主 agent 收口 BIM-LW1A，并在独立提交中保留本批能力边界。收口后才进入 BIM-LW1B；当前不得宣称 Blender、Open IFC、Revit Bridge 或 OBJ / FBX / STL 转换已经可用。
