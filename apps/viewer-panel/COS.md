# 面板的私有 COS 缓存

服务使用标准私有 COS 桶和 HTTPS，对象键以 `viewer-preview/panel/<模型 UUID>/` 为前缀。直接下载使用最长十分钟的 COS GET 或 HEAD 签名，截止时间同时受分享和模型期限约束。向 COS 提交的对象包含几何、索引、完整属性分片、预览图及清理清单。上传完成之后，模型打开与另建分享均复用这一套对象。

服务可读取 `VIEWER_COS_CREDENTIALS_FILE` 指向的 0600 旧版 .properties 配置，键为 `delivery.file-delivery.cos.region`、`.bucket`、`.secret-id`、`.secret-key`（后三项同一前缀）。也可设置 `VIEWER_COS_BUCKET`、`VIEWER_COS_REGION`、`TENCENTCLOUD_SECRET_ID`、`TENCENTCLOUD_SECRET_KEY`，临时凭据另设 `TENCENTCLOUD_SESSION_TOKEN`。客户端使用 `cos-python-sdk-v5==1.9.44`。应用需要本前缀的 PutObject、GetObject、HeadObject 和 DeleteObject，以及该桶 GetBucketVersioning。桶应保持私有、版本控制从未开启；有历史版本的桶不适合用普通删除保证清除全部存储。

浏览器使用实际面板域名直连 COS。沿用旧分享域名时使用既有规则，使用新域名时向原有 CORS 规则追加实际面板的完整 origin，允许 GET 和 HEAD、需要的请求头，并暴露 ETag、Content-Length 和 Content-Encoding。本地测试应使用经同意的来源。每个独立模型仅能读取自身完整清单列出的文件。

2026-12-03 在专用桶用本次新建的测试模型实测，签名 GET 对 `https://viewer-preview.zhuoyusmart.top` 返回了对应的 `Access-Control-Allow-Origin`。对 `https://collab.zhuoyusmart.top` 的相同请求返回 200 但缺少此响应头。员工面板若挂在后者，部署前需追加该来源，否则浏览器会拦截员工预览的模型读取。

## 30 天删除

应用按数据库中的模型截止时间回收，COS 生命周期规则负责 Mac 离线时的独立清理。部署管理员在 COS 控制台的生命周期设置中**新增一条规则**，选择前缀 `viewer-preview/panel/`，状态为启用，当前版本在创建满 30 天后删除。规则匹配本面板的对象和清理清单。COS 按存储桶生命周期调度实际删除；精确到授权截止时间的访问限制由面板实施。已有更广前缀的规则若设置了更短期限，应先核对两者的重叠范围。

使用 COS SDK 管理规则时，先用 `get_bucket_lifecycle` 导出完整现有配置。只有明确返回无生命周期配置时，才使用 `{"Rule":[]}`。在发布目录执行下面的命令得到合并草稿。

```sh
python3 cos_lifecycle.py existing-lifecycle.json merged-lifecycle.json
diff -u existing-lifecycle.json merged-lifecycle.json
```

草稿仅增加 `zhuoyu-viewer-panel-30-days`。提交前重新读取当前配置、确认与导出基准一致，再由有桶管理权限的管理员对正确桶调用 `put_bucket_lifecycle(Bucket=bucket, LifecycleConfiguration=merged)`，并读回核对所有原规则与新增规则。运行面板的账号只需上述对象权限和桶版本查询。仅执行合并脚本不会启用云端删除。
