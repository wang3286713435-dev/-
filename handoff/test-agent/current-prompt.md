# 测试 Agent 当前任务：BIM-LW1B Blender 隔离转换 Worker 验收

工作目录：`/Users/vc/Documents/数字化交付平台`

只验收 `BIM-LW1B`。不要要求 Open IFC、Revit Bridge、IFC / RVT 新转换或真实项目全量推广。

## 1. 核心验收

- 复用 LW1A conversion job / attempt / artifact / ticket / Viewer，没有第二套平行系统。
- OBJ / FBX / STL 会真实经 Blender 生成有效 GLB 和可解码 PNG。
- HTTP 创建请求快速返回 `QUEUED`，不在请求线程执行 Blender。
- worker 使用 claim / lease，单任务失败不阻塞队列，过期 lease 可恢复。
- 重复/并发提交幂等；重试新增 attempt，不重复 active artifact。
- 临时工作区任务后清理，源对象不修改。
- 产物经受控 ticket 在 LW1A Viewer 真实非空白加载。
- Viewer 明确显示 `QUICK_3D · BLENDER` 与低精度边界。

## 2. 安全与配置

- 默认关闭，未配置时安全降级，不假 READY。
- 配置后 capability 可用，但 API/前端/日志不出现 Blender 路径、临时路径或原始命令。
- 超大、超时、内容无效和 Blender 错误返回业务化失败。
- 未登录、无权限、跨项目、未 `confirmed=true` 必须被后端拒绝。
- 不暴露 NAS 路径、bucket、object key、storage URI、token、secret、SQL 或 raw row。
- 不移动、删除、重命名或覆盖真实 NAS / MinIO 原始文件。

## 3. 范围检查

- 不修改 V43；如有新字段必须追加 V44。
- 不修改 `docs/**`。
- 不改 Hermes、语义索引、工程主数据、下载或 NAS 写入主线。
- 不开发 IFC / RVT / NWD / NWC 新转换。
- 新增运行期文件、V44 和专项脚本已纳入 Git；无关 Hermes 文档未纳入。

## 4. 必跑

```bash
./backend/mvnw -f backend/pom.xml -pl delivery-app -am -DskipTests package
corepack pnpm --dir frontend build
curl -fsS http://127.0.0.1:8080/actuator/health

bash scripts/dev/check-bim-lw1b-blender-worker.sh
bash scripts/dev/check-bim-lw1a-native-gltf-preview.sh
bash scripts/dev/check-bim-lw0-multi-provider-contract.sh
bash scripts/dev/check-8b-gd1-glandar-adapter-skeleton.sh
bash scripts/dev/check-m3g8-object-first-read-fallback.sh
bash scripts/dev/check-phase2-batch4-file-access.sh http://127.0.0.1:8080 admin 123456 503 506

git diff --check
git diff --cached --check
```

如有 V44，必须在当前库与临时干净库验证。

## 5. 浏览器轻验

- 打开一个固定样本的 READY Blender 产物，确认画布非穽。
- 旋转、缩放、重置、全屏和移动触控不回归。
- 缩略图可见；缩略图失败时页面不白屏。
- 葛兰岱尔 READY Viewer 只做一次短回归，不创建新厂商转换任务。

## 6. 分级

### P0

- 跨项目读取、敏感信息泄露、修改真实原始模型。
- 子进程命令注入或任意本机文件读取。
- 破坏 LW1A 或葛兰岱尔 READY Viewer。

### P1

- 任一 OBJ / FBX / STL 无法真实转换或 Viewer 空白。
- HTTP 请求线程同步运行 Blender。
- worker 重复处理、失败阻塞队列、lease 无法恢复或临时文件不清理。
- 重复任务/产物、重试无新 attempt，或旧 ticket 读取新版本。
- 新迁移当前库/干净库失败。
- 新增运行期文件或脚本未跟踪。

### P2

- 非核心视觉细节。
- 既有 Vite / Three.js chunk warning。
- 当前无真实项目 OBJ / FBX / STL 样本，但固定样本闭环完整。

## 7. 报告

完成后覆盖写入：

`handoff/test-agent/latest-report.md`

明确给出 P0 / P1 / P2、三种格式真实转换证据、worker 异步性、lease / 重试 / 清理证据、Viewer 证据、历史回归和是否建议收口。不提交 commit。
