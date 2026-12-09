# 手机 IFC 样例预览

这组工具把单个用户授权 IFC 交给固定镜像的离线 worker，再用本分支共享 Viewer 查看。用户已明确允许在主 Windows worker 完成前采用 Mac 临时转换。它不连接正式数据库，不上传模型，不发布正式 READY。

## 临时公网预览

既有预览可通过 `serve-temporary-share.py` 增加有期限的只读分享入口，隧道只能指向该脚本监听的 `127.0.0.1:15457`，不直接开放未授权的15455上游。分享配置必须在仓库外、当前用户独占读取（600），包含随机高熵 `token` 和整秒截止时间 `expiresAtUnix`。脚本不创建正式平台分享记录。

入口以303换取安全会话Cookie，移除地址中的分享凭据；临时bootstrap兼容样例fetch的凭据策略。原模型及Worker字节保持不变。运行、撤销、验证结果和限制见 [临时公网分享交付记录](../../../docs/deliverables/2026-11-06-viewer-temporary-public-share.md)。应转发最初的完整分享链接，不能把打开后已移除凭据的地址栏URL当作新的分享入口。

## 多专业叠图预览（0.3.0）

多专业源文件分别转换、分别保留身份，在同一共享 Viewer 场景中叠合。正式宿主使用 `ViewerBootstrap.modelSources` 的逐源会话合同；以下 JSON/HTTP 服务只用于本机隔离测试，不能替代正式平台授权。

标准独立几何分析未完成时，可显式使用 [MAC_NATIVE_PREVIEW](MAC_NATIVE_PREVIEW.md) 的开发路径。该路径检查语义构件覆盖、完整属性分片与固定转换器单位探针，保留 `independentGeometryValidation=NOT_COMPLETED`；原SDK的子几何诊断必须保存，不以构件计数相同宣称子几何完整。

先为每个源生成独立的 artifacts，再写一份 `bim-viewer-federation-server/1` 配置：`coordinateSystemKey` 为已核对的共享源坐标标识，`members` 中每项提供 `key`、`name`、`discipline`、`fileName`、`expectedSourceSha256` 与 `artifactsDirectory`。标准候选还需提供绑定该 frag SHA 的 `geometryUnit`；原生本机预览从 manifest 取得显式单位。不同项目/坐标来源不能仅凭包围盒接近认作可叠合。

```sh
node workers/bim-fragments-worker/viewer-preview/scripts/build-federation.mjs \
  '/完整路径/新的独立构建目录'
python3 scripts/dev/mobile-ifc-preview/serve-federation-preview.py \
  --dist '/完整路径/新的独立构建目录' \
  --config '/完整路径/叠图服务配置.json' \
  --bind 0.0.0.0 --port 15455
```

构建器拒绝覆盖已有目录，避免替换运行中的旧单模型预览。服务启动时逐文件校验全部 manifest 声明的 SHA/大小，仅开放明确路由；不暴露本机目录、源IFC、配置或API。Viewer顶部的叠图图标打开专业开关，构件树按模型、类别、类型组织；各模型的手动隐藏、选择、属性和工具身份独立维护。

独立夹具验收使用 `check-federation.cjs`（同GUID/同localId、米/毫米、非零源放置、双端真实GPU交互）；真实模型验收使用 `check-federation-actual.cjs`，通过 `FEDERATION_ACTUAL_URL`、`FEDERATION_ACTUAL_CONFIG`、`FEDERATION_ACTUAL_INVENTORY` 和 `FEDERATION_ACTUAL_QA_DIR` 指定本轮来源。业务样本/独立夹具/旧单源回归的证据分别保存，不把手机触摸模拟当作真机验收。

## 转换

```sh
python3 scripts/dev/mobile-ifc-preview/convert-native.py \
  --local-sharded-preview \
  --source '/完整路径/模型.ifc' \
  --expected-sha256 '该文件的完整SHA256'
```

需要本机已有脚本固定的 ARM64 IfcOpenShell 与 Fragments Docker 镜像。两个阶段顺序运行，每次创建新的私有 attempt，不覆盖上一次产物；成功后检查 `result.json`、`SHA256SUMS` 和 `artifacts/`。镜像禁网、只读运行，源 IFC 不修改。`convert-sample.py` 为本机隔离转换的基础校验工具，不作为 Windows 调度器；主 worker 完成后使用现有派发与回传契约整合，不能把临时成功说成平台主 worker 已完成。

`--local-sharded-preview` 明确生成 `MAC_PREVIEW_SHARDED / LOCAL_PREVIEW_ONLY`，不属于标准候选或正式 READY。每个构件的完整属性记录原样保存在 `properties/component-数字.json`，`properties.json` 仅为标识清楚的搜索摘要；手机只按需下载对应完整属性。当前样例完整属性 JSON 为 222,671,775 字节，超出标准候选单文件 128 MiB 预算，因此标准流程被保留并正确拒绝，本地预览没有提高该预算。

已有同源、同校验值的成功 IfcOpenShell 证据时，可加 `--existing-evidence '/旧attempt/evidence-work/evidence'` 避免重复分析。复用前会核对源、固定镜像构建身份和全部证据文件。

独立重新核验临时预览（默认只读）：

```sh
python3 scripts/dev/mobile-ifc-preview/verify-local-preview.py --attempt '/本次attempt'
```

校验包含全部产物与分片的 SHA/大小、源 IFC、独立构件覆盖、构件身份、无环空间树、真实 PNG 尺寸，以及从全部分片反向重建完整原属性 JSON。临时 manifest 保持 `readyForBimView=false`、`standardCandidateCompliant=false`。

## 构建与查看

```sh
pnpm --dir packages/bim-viewer-runtime install --frozen-lockfile --ignore-scripts
pnpm --dir packages/bim-viewer-runtime test
pnpm --dir workers/bim-fragments-worker/viewer-preview install --frozen-lockfile --ignore-scripts
pnpm --dir workers/bim-fragments-worker/viewer-preview build
python3 scripts/dev/mobile-ifc-preview/serve-preview.py \
  --dist workers/bim-fragments-worker/viewer-preview/dist \
  --artifacts '/本次attempt/artifacts' \
  --classification '/独立证据目录/engineering-classification.json' \
  --classification-v2 '/增强分类目录/engineering-classification.json' \
  --material '/独立证据目录/source-opacity.json' \
  --bind 0.0.0.0 --port 15443
```

本机访问 `http://127.0.0.1:15443/`。手机使用这台 Mac 的局域网 IP 和同一端口；需要同网可达，且 Mac 与服务保持运行。服务器只提供构建目录、固定模型产物及严格匹配的数字构件属性分片，拒绝目录列表、路径穿越和越界符号链接，不提供整个仓库。

当前泰润样例入口明确配置独立旁车的固定 URL、大小与 SHA-256。服务器的 `--classification` 只映射旧版 `/assets/engineering-classification.json`，`--classification-v2` 只映射当前 `/assets/engineering-classification-v2.json`，`--material` 只映射 `/assets/model-appearance.json`；不开放它们所在的目录。保留旧路由供已打开旧页面读取，不修改冻结证据。生成新样例时须同时更新入口中的精确描述，不能沿用泰润的身份和摘要。旁车校验失败时应暴露失败，不能悄悄回退为灰色或错误透明度。

分类旁车通过 `derive-engineering-classification.py` 从原 IFC 明确的 `IfcRelDefinesByType` 关系提取，不按名称猜测；原 IFC 类别和 GlobalId 保留。原始产物目录及 manifest 保持冻结，派生显示证据写在独立目录中。

`enrich-engineering-classification.py` 继续只读提取真实族/类型、系统成员、类型规格来源，生成 `/2` 分类证据并重新绑定原源文件/产物。分类树默认“类别 → 真实族/类型 → 构件”，支持真实楼层/系统筛选、搜索祖先路径和整组显隐；同名类型按身份区分。当前样例包含 976 个类型、256 个系统，11,601 个几何构件全部覆盖。此样例侧车不是正式 Worker 数据合同。

两个入口共用模型显示策略：协同配色与 `USER_OPACITY` 显示预设，0.3.5起默认100%不透明，颜色面板可在0–100%间调整，隔离关闭后恢复用户值。源alpha和混合材质事实仍按公开元数据读取、校验并保留为证据，但不限制用户主动设置的显示不透明度。固定样例原alpha证据同时绑定source、fragment、index和manifest，不能用于别的模型；不使用pinned SDK已知错误的`getItemsMaterialDefinition`。

构件展开先以公开 Editor 串行提交权威 target，再以语义 ID 驱动 420ms GPU 位移过渡。准备阶段仅保留上一真实画面，不能以截图或相机运动冒充动画；动画逐帧只更新 uniform，不逐帧 Editor。加载的 Shell 使用语义偏移，Wire 阶段临时使用公开端点的低 LOD 表现，结束后释放并恢复官方 target 的材质/可见状态/冻结状态。软件渲染、大模型和手机实机的流畅度必须分别记录，不能仅凭设定 420ms 宣称验收完成。

## 浏览器验收

将 `NODE_PATH` 指向已安装 Playwright 的 node_modules，`PREVIEW_QA_DIR` 指向尚不存在的证据目录，并替换为这台 Mac 实际的局域网 IP 后执行。手机验收使用 LAN HTTP，不能用 localhost 的安全上下文特例代替：

```sh
PREVIEW_URL='http://192.168.1.68:15443/' \
PREVIEW_QA_DIR='/完整路径/本次浏览器QA' \
node scripts/dev/mobile-ifc-preview/check-preview.cjs
```

脚本实际读取产物并验证桌面点选、手机单指旋转、双指缩放和平移、短按详情、取消/多指/长按不误选、构件树搜索与定位、44px 控件、全屏退路和横屏。证据包含截图和 JSON；失败不跳过，也不作为 PASS。浏览器触屏模拟不替代 iPhone、Android 或微信真机验收。

分类树定向复现可分别运行 `check-category-tree.cjs --scope desktop` 与 `--scope phone-layout`，复用同样的 `PREVIEW_URL`、`PREVIEW_QA_DIR` 和 `NODE_PATH`。它依赖当前样例 `/2` 证据路由，每次在指定目录下新建唯一子目录，不覆盖原回执；不强制软件 GPU。`phone-layout` 检查375、390竖屏和812横屏。历史原脚本的桌面/手机分项及布局结果已经留档；合并后的可复用入口仅做语法检查，没有重跑新整套，不据此宣称整体通过。真实 M4 Chrome 的最终动画与可见性修复另外通过 CUA 定向验证，详见交付记录。

## 两个入口共用的实现

- `packages/bim-viewer-runtime/src/main.js` 是唯一的相机、构件和渲染核心。
- `src/session-entry.mjs` 始终使用生产会话交接；`viewer-preview/src/main.js` 仅显式传入固定样例模式。URL 参数不能把生产模式切换为样例模式。
- `viewer-touch-guard.mjs` 统一 8px / 500ms 短按规则，多指、拖动、取消、长按与后台中断不拾取。
- `collaboration-frontend/src/components/viewer/MobileBimViewer.vue` 是协同手机嵌入组件，使用精确来源和 MessageChannel，保留项目、模型和固定修订身份。
- 权威来源、父窗口校验补丁及回流文件指纹见 `packages/bim-viewer-runtime/SOURCE-PROVENANCE.md` 和 `source-provenance.json`。

当前分支原先关闭的业务路由保持原状态。后续整合到 W1 时应保留其 `/viewer/mobile` 和员工共享 frame 接线，合入本次共享核心改动，并核对两个入口实际加载的构建指纹；不能只比较包名。小程序登录、短会话、固定版本、撤权与 Office/项目切换原有行为仍由各自链路负责。
