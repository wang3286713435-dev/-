# IFC Viewer 可调高亮与 BIM-LW Worker 灰度实施计划

## 目标

完成默认 `#FFD400`、本地可调的 Viewer 选中高亮，通过真实 IFC 验收；随后把 BIM-LW、Windows Worker、Viewer 完整候选安全合入最新 main，并以一台节点、单模型、并发 1 启动正式灰度。

## 当前基线

- BIM-LW 候选：`codex/bim-worker-windows-integration-20260809@0808f238`。
- main：`2363d54b`，当前工作目录非干净，只允许作为只读基线。
- merge-base：`d008cf4b`；main 与候选分别为 8、44 个独有提交。
- main 已使用 V89（断点续传权限）和 V90；候选 V89 是远程 Worker 台账，集成时必须顺延到 V91 或重新检查后的下一个空闲版本。
- 当前正式发布、数据库、Worker、Retry 和模型队列不在本计划编写阶段修改。

## 阶段 H：Viewer 高亮实现

### H1 偏好领域测试

1. 在 `viewer-colors.node-test.mjs` 新增一条失败测试：V2 默认高亮为 `#FFD400`，合法覆盖被接受，无效覆盖回退默认。
2. 在 `viewer-colors.mjs` 增加统一 Viewer 样式结构，保留既有分类色解析。
3. 运行单测并取得红→绿证据。

### H2 V1 偏好迁移

1. 增加失败测试：已有 V1 分类色可以迁移进 V2，未配置高亮时补默认黄色。
2. 实现 `ifc-palette.v1 → ifc-style.v2` 的非破坏迁移；不删除 V1。
3. 覆盖损坏 JSON、本地存储禁用和未知字段。

### H3 颜色面板与运行时

1. 增加失败测试：面板存在“选中高亮”颜色输入、十六进制值与独立恢复按钮。
2. 把所有选中色调用从常量改为当前 Viewer 样式偏好。
3. 修改高亮时只更新当前选中构件；没有选择时不得触发模型重绘。
4. “全部恢复”同时恢复分类色和高亮色；取消选中继续恢复类别色。
5. 复跑拖动防误触、迟到拾取、隐藏与恢复全部测试。

### H4 真实 IFC Viewer 验收

1. 用同一真实 Fragments 包启动 15443 隔离 Viewer。
2. 验证默认黄色、修改颜色、刷新保留、单项恢复、全部恢复。
3. 实测选中/取消延迟并检查白色残留。
4. 验证旋转、右键平移、缩放、重置、隐藏和 Range 读取。
5. 执行 Viewer 12+ 项、Worker 84+ 项、类型检查和构建。

## 阶段 I：最新 main 干净集成

### I1 创建隔离集成工作树

1. 重新读取 main SHA、最高迁移和正式运行指纹。
2. 从最新 main 创建 `codex/bim-lw-viewer-main-integration-20260810` 干净工作树。
3. 保存候选分支恢复指针；不修改当前 dirty main 目录。

### I2 合并完整候选链

1. 合并 Viewer 验收后的候选 HEAD，而不是只摘取末尾 Viewer 提交。
2. 解决 main 的 8 个新增提交与候选 44 个提交的实际冲突。
3. 将候选远程 Worker V89 及所有脚本、测试、文档引用一致顺延到 V91；若 main 又新增迁移，重新计算空闲编号。
4. 禁止改写 main 已执行的 V88–V90 内容和校验和。

### I3 集成门禁

1. MySQL 8.4 fresh `V1 → 最新`、`V90 → 最新`、含候选历史数据升级全部通过。
2. 后端完整测试、统一 JAR、OpenAPI、DataHub、Collab、共享契约、Viewer 和 Windows Worker 全绿。
3. 复跑 mTLS、租约、精确源、8+1 上传发布、迟到保护、恢复、清理 ACK 和回滚制品。
4. 敏感字段扫描为零；正式 8080 和正式数据库保持未改。
5. 形成 `GO_FOR_FORMAL_DEPLOYMENT / NOT_DEPLOYED` 交接报告。

## 阶段 D：正式部署与单模型灰度

### D1 关闭状态部署

1. 备份正式数据库和 JAR，记录 PID、Flyway、JAR SHA、配置及健康指纹。
2. 暂停相关入队，迁移正式数据库并切换统一 JAR/独立 mTLS 网关。
3. 保持 Worker、Retry、批量入队和 Viewer 新入口关闭。
4. 验证现有 DataHub、Collab、小程序、文件与对象化能力无回退。

### D2 单模型闭环

1. 仅启用一台 Windows 节点，并发 1。
2. 只选择一个已对象化且具备准确 current revision/source binding 的 IFC 入队。
3. 验证内网下载、转换、8+1 产物、正式 MinIO 上传、READY 原子发布、DataHub/Collab Viewer、临时工作区删除和清理 ACK。
4. 验证源版本漂移、Worker 中断、重试和迟到发布均不会覆盖 current READY。
5. 记录耗时、吞吐、峰值磁盘和完整日志；不以候选结果代替正式证据。

### D3 扩大灰度

1. 按 `2 → 20 → 100 → 全量` 扩大，每批单独验收。
2. 任何一批出现严重失败即暂停领取，保留成功产物与台账。
3. 只有上一批的成功率、P95、Viewer 可读率和清理率达到门槛，才能进入下一批。

## 完成定义

- `VIEWER_ACCEPTED`：黄色高亮和 Viewer 回归完成。
- `GO_FOR_FORMAL_DEPLOYMENT`：干净 main 集成和全门禁完成，尚未部署。
- `FORMAL_CODE_DEPLOYED / WORKER_OFF`：正式代码与台账已部署，但没有模型领取。
- `SINGLE_MODEL_E2E_PASS`：一个真实正式 IFC 闭环通过。
- `PLATFORM_ROLLOUT_ACTIVE`：用户批准并进入 2/20/100/N 灰度。
- `PLATFORM_LIGHTWEIGHT_READY`：全部准入对象化模型拥有与准确版本绑定、可被 Viewer 读取的 READY 包。
