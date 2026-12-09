# 本地 Mac 原生功能预览

`convert-mac-native-preview.py` 是独立的离线预览工具，不修改标准 Worker、旧 `MAC_PREVIEW_SHARDED` 或正式候选状态。

```sh
python3 scripts/dev/mobile-ifc-preview/convert-mac-native-preview.py \
  --source /absolute/path/model.ifc \
  --expected-sha256 <source-sha256> \
  --output-root /absolute/path/native-previews/model-key
```

每次建立新的 `fresh-attempt-*`，冻结本次脚本副本及 SHA。源 IFC 以只读挂载进入无网络、只读根文件系统、受 CPU/内存限制的固定 arm64 镜像。工具只会因自身阶段超时停止自身创建的容器，不管理其他转换任务。

1. 固定 IfcOpenShell 只读取源 `IfcProduct` 身份、representation、单位和语义候选清单，**不调用 `geom.create_shape`**。
2. 固定 Fragments/webIfc 转换源文件。每次还用米、毫米源的已知尺寸小模型实测输出几何单位，记录 converter、inspector、SDK、webIfc、WASM 的代码 SHA。
3. 按源 expressID、GlobalId、IFC 类逐项核对实际几何。语义候选中缺失或额外的几何逐项记录在 quality report。
4. 保留 inspector 提供的每个几何构件完整原属性记录，按构件分片；另外生成只有标量属性的小摘要。完整属性原 JSON 的 SHA/字节数逐记录流式核算，不为计算总量拼接整个模型的 JSON 字符串。
5. 主机再次核对每个文件与属性分片的 SHA/大小、构件身份、完整属性重构、转换单位和图片。通过后一次重命名发布整个 `artifacts/` 目录。

完整产物沿用 `bim-lw-local-preview-artifact-set/1` 和旧预览 slot/属性路径布局。新 profile 为 `MAC_NATIVE_PREVIEW`；无论属性总量小于或大于 128 MB，均明确标记：

```json
{
  "publicationState": "LOCAL_PREVIEW_ONLY",
  "readyForBimView": false,
  "standardCandidateCompliant": false,
  "localPreview": {
    "independentGeometryValidation": "NOT_COMPLETED",
    "validationProfile": "SEMANTIC_REPRESENTATION_COVERAGE"
  }
}
```

有 representation 只表明源文件声明了表示信息，不能证明另一个引擎成功计算过几何。`sourceRepresentationCoverage` 因此始终保留 `NOT_VERIFIED_BY_INDEPENDENT_TESSELLATION`，不得据此生成标准 `expectedAnalysis`、宣称标准完整或正式 READY。小探针仅证明固定转换器的输出坐标单位，不代替本次业务模型的独立几何核算。

源属性数值和源单位声明完整保留；模型几何单位单独通过 `geometryUnit` + `geometryFrameEvidence` 证明，避免把源毫米属性与转换后的米几何混用。工具不猜测专业名称，不按文件名、GUID 或构件 ID 采取特殊转换，不自动调整源标高。

每次 attempt 保留 `request.json`、冻结 helper、源语义清单、容器命令/状态/日志、`verification.json`、`result.json` 和全部产物 `SHA256SUMS`。失败 attempt 保留诊断文件，未通过的目录不会发布为 `artifacts/`。

验证：

```sh
node --test scripts/dev/mobile-ifc-preview/mac-native-preview-core.test.mjs
python3 -m unittest discover -s scripts/dev/mobile-ifc-preview -p test_mac_native_preview.py
```

真实容器 smoke 输入为同目录 `fixtures/mac-native-preview-smoke.ifc`，包含一个毫米源的 2×3×4 m 构件和一条原始长度属性。其结果只证明本地打包链路；浏览器/GPU、触摸操作和业务模型是否对齐仍需另外验收。
