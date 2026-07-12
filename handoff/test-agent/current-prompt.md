# 测试 Agent 当前任务：BIM-LW1A 通用任务台账与原生 GLB 预览验收

工作目录：

`/Users/vc/Documents/数字化交付平台`

只验收 `BIM-LW1A`。不要测试或要求 Blender、IfcOpenShell、web-ifc、Revit Bridge、OBJ / FBX / STL 转换。

## 一、验收重点

### 1. 范围

- 允许：通用 conversion job / attempt、现有 derivative / preview artifact 复用、原生 GLB/自包含 GLTF、artifact ticket、Three.js Viewer、专项脚本和 handoff 报告。
- 禁止：Blender worker、IFC/RVT 新转换、葛兰岱尔主线重构、Hermes、语义索引、工程主数据、下载链路、`docs/**`。
- 新增运行期文件和专项脚本必须纳入 Git 跟踪；无关 Hermes 文档不得纳入。

### 2. 真实闭环

使用开发 agent 提供的有效小型 GLB fixture 验证：

```text
对象存储源文件
-> NATIVE_GLTF job
-> attempt
-> derivative / preview artifact
-> artifact ticket
-> Three.js Viewer 非空白加载
```

不能只检查 API 字段或源码字符串。必须至少做一次真实 Viewer 加载和 canvas 非空白检查。

### 3. 状态与幂等

- job 必须绑定 active object version，artifact 必须能通过直接字段或 derivative 关系追溯到该 job 与源对象版本。
- 重复提交返回同一有效结果或等价幂等结果，不增加重复 active artifact。
- 文件对象版本变化时，旧 artifact 不能被当作新版本。
- `NATIVE_GLTF` 只有真实闭环通过才可显示可用。
- Blender / Open IFC / Revit Bridge 继续为 `PLANNED`。
- 不得创建新的葛兰岱尔任务。

### 4. 权限与安全

- 未登录、跨项目、无任务提交权限的用户被后端拒绝。
- artifact ticket 必须短时有效并绑定用户、项目、artifact 和动作。
- API、响应头、页面和错误不得包含 NAS 路径、bucket、object key、storage URI、MinIO endpoint、token、secret、SQL 或 raw row。
- 测试不得移动、删除、重命名或覆盖真实 NAS / MinIO 原始文件。

### 5. 格式边界

- GLB 可真实预览。
- GLTF 只有自包含资源才可支持。
- 带外部 `.bin`、纹理或相对 URL 的 GLTF 必须明确失败，不能显示成功。
- `QUICK_3D` 页面不得出现构件身份、构件属性或正式工程审查承诺。

## 二、必跑

```bash
cd /Users/vc/Documents/数字化交付平台

./backend/mvnw -f backend/pom.xml -pl delivery-app -am -DskipTests package
corepack pnpm --dir frontend build
curl -fsS http://127.0.0.1:8080/actuator/health

bash scripts/dev/check-bim-lw1a-native-gltf-preview.sh
bash scripts/dev/check-bim-lw0-multi-provider-contract.sh
bash scripts/dev/check-8b-gd1-glandar-adapter-skeleton.sh
bash scripts/dev/check-m3g8-object-first-read-fallback.sh
bash scripts/dev/check-phase2-batch4-file-access.sh http://127.0.0.1:8080 admin 123456 503 506

git diff --check
git diff --cached --check
```

Flyway 必须检查当前数据库和临时干净数据库。

## 三、浏览器轻验

- 在隔离测试项目打开原生 Viewer。
- 桌面视口检查模型可见、旋转、缩放、重置、全屏。
- 手机视口检查画布不溢出，基础单指/双指操作可用。
- 返回后保持原项目和来源上下文。
- 葛兰岱尔 READY Viewer 做一次短回归，不做新的真实转换。

## 四、分级

### P0

- 白屏、跨项目读取、敏感存储信息泄露。
- 修改或损坏真实模型。
- 擅自安装/调用 Blender、Open IFC 或 Revit Bridge。
- 葛兰岱尔已有 READY Viewer 完全不可用。

### P1

- GLB 不能完成真实端到端预览。
- canvas 空白或模型无法旋转/缩放。
- job / attempt / artifact 不可追踪或重复提交不幂等。
- ticket 权限、过期或项目绑定失效。
- 新迁移在当前库或干净库失败。
- 新增运行期文件或专项脚本未纳入 Git。

### P2

- 非核心视觉细节。
- 既有 Vite chunk warning。

## 五、报告

完成后覆盖写入：

`handoff/test-agent/latest-report.md`

明确给出 P0 / P1 / P2、真实 Viewer 证据、任务数变化、测试数据清理情况，以及是否建议主 agent 收口 BIM-LW1A。不要提交 commit。
