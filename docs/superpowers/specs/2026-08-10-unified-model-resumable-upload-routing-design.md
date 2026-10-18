# 统一模型分片上传与轻量化分流设计

## 目标

模型文件和普通文件共用同一套拖拽上传、分片、断点续传、病毒扫描、冲突处理、文件台账和 MinIO 对象版本。平台不再要求用户选择另一条“模型上传”链路。

## 固定流程

1. 浏览器将所有文件送入统一上传会话。
2. 服务端按文件名后缀和 MIME 识别 IFC、RVT、GLB、GLTF、OBJ、FBX、STL。
3. 上传完成后创建或更新同一 `fileId` 的不可变修订和 active object version。
4. 模型修订以 `PROCESSING` 进入模型生命周期；文件本体仍立即可通过统一权限下载和 Range 读取。
5. 平台创建或复用该文件唯一的模型身份，并记录 `model.lightweight.requested` 请求。请求必须精确绑定 `projectId`、`modelId`、`fileId`、`revisionId`、`objectVersionId`、checksum 和 size。
6. BIM-LW 准入模块消费请求后，按 rollout/admission 规则创建转换 job。上传链路不得直接启动 Worker、抢 lease 或绕过准入闸门。

## 版本行为

- 新模型文件创建模型身份并等待轻量化。
- 同目录同名覆盖创建同一文件的新修订和新对象版本，不覆盖旧对象。
- 已有 READY Viewer 在新修订处理期间继续指向旧 published revision；新产物全部通过后才原子切换。
- 上传成功只表示模型源文件已安全保存并可读取，不表示 Viewer 已生成。

## 安全边界

- 不复制文件台账、对象台账或上传字节。
- 不在事件、API 或日志暴露 NAS 路径、bucket、object key、storage URI 或密钥。
- 模型绑定或轻量化请求记录失败时，整个上传提交事务失败关闭，不得把条目标记为 `AVAILABLE`。
- Worker 与 Retry 默认关闭；本候选不进行正式转换、READY 发布或批量入队。
