# FILE-DELIVERY-1 腾讯 COS 私有缓存接入

## 结论

COS 是可删除的高速下载缓存，不是公司文件主存。应用通过 `TencentCosCacheGateway`
和腾讯 COS Java SDK 直接访问，禁止把 Bucket 通过 FUSE、cosfs 或本地目录挂载到主机。
公司 MinIO 的固定 revision、objectVersion、SHA-256 和大小仍是唯一源身份。

## Bucket 与地域校验

1. Bucket 名必须使用完整名称并包含腾讯云 AppID 后缀，例如 `cache-1250000000`。
2. Region 使用控制台显示的地域标识，例如 `ap-guangzhou`，不能填写城市中文名。
3. 启动后候选执行 `HeadBucket`，比较返回地域与配置地域；不一致立即返回
   `COS_TEMPORARILY_UNAVAILABLE`，不创建缓存任务。
4. Bucket 必须为私有读写并启用服务端加密。应用发起每个分片对象时同时请求 SSE-COS。

腾讯官方参考：

- Java SDK：https://cloud.tencent.com/document/product/436/10199
- 分块上传：https://cloud.tencent.com/document/product/436/65935
- CAM 授权：https://intl.cloud.tencent.com/document/product/436/30580?lang=en

## 最小 CAM 权限

运行以下命令生成绑定单一 Region、Bucket 和 prefix 的策略：

```bash
scripts/dev/render-file-delivery-cos-cam-policy.sh \
  ap-guangzhou cache-1250000000 datahub-file-delivery
```

策略只含 Bucket 地域核验和指定 prefix 内的 GetObject、DeleteObject、
InitiateMultipartUpload、ListParts、UploadPart、CompleteMultipartUpload、
AbortMultipartUpload。不要授予预设全读写策略或任何 `resource: *`。

## 私密配置

在服务器本机交互执行：

```bash
scripts/dev/configure-file-delivery-cos.sh
```

脚本以隐藏输入接收 SecretKey，将配置写入：

```text
~/.zhuoyu-delivery/file-delivery-cos.properties
```

目录权限为 `0700`，文件权限为 `0600`。模板中的三个开关默认都为 `false`；
测试 Bucket 验收和正式发布分别授权前不得打开。密钥不能复制进 Git、plist 或聊天。
脚本还会生成独立的版本化 AES-GCM 提取码密钥。`extract-code-encryption.keys.*`
只能保存在该私密文件中，不得写入数据库、日志或客户端配置；删除仍在使用的密钥
版本时，解析分享将关闭失败，直至恢复密钥或由原创建者重建链接。

已有正式配置只缺少提取码密钥时，必须使用保留现有内容的原子补键模式，不能重新
执行首次配置流程：

```bash
scripts/dev/configure-file-delivery-cos.sh --ensure-extract-code-key v1
scripts/dev/check-file-delivery-cos-config.sh
```

补键模式具有幂等性；发现重复、半配置或版本冲突时会关闭失败，且不会输出密钥。

LaunchAgent 只引用私密文件路径：

```text
--spring.config.additional-location=file:/Users/vc/.zhuoyu-delivery/file-delivery-cos.properties
```

## 传输资源边界

公司源对象到 COS 由缓存 Worker 直接使用 COS SDK 分片上传，不经过云服务器 HTTP
代理。默认 `max-concurrent-files=1`、`max-concurrent-parts=2`，单文件最多并行两片；
`max-in-flight-bytes=67108864` 限制并行分片的总内存预算。并发文件和分片都只允许
配置为 1 至 4，并且 `part-size-bytes * max-concurrent-parts` 不能超过内存预算。

`max-bytes-per-second=0` 表示应用不主动限速，实际速度由公司上行、MinIO 读取和 COS
入口共同决定；也可配置 1 MiB/s 至 1 GiB/s 的全局上限，避免缓存准备挤占业务带宽。
上传失败仍保留 multipart 恢复、租约和 fencing 校验；终止失败任务前必须清理远端
multipart。完整对象 HEAD 与逐段 SHA-256 校验通过后才允许标记 READY。

## 隔离验收

只对专用测试 Bucket 和精确测试 prefix 运行：

```bash
scripts/dev/check-file-delivery-cos-isolated.sh \
  ~/.zhuoyu-delivery/file-delivery-cos.properties
```

1. `HeadBucket` 成功且 Region/完整 Bucket 名一致。
2. 创建 multipart、上传两个 part、`ListParts` 恢复、complete 后 HEAD 大小和
   `source-sha256` 元数据一致。
3. 最小 Range GET 返回正确字节；五分钟签名 URL 可读且过期后失效。
4. abort 后无残留分片；delete 后 HEAD 关闭式失败。
5. 撤销一项 CAM 权限、填错 Region/Bucket 或缺少配置时，均稳定返回
   `COS_TEMPORARILY_UNAVAILABLE` 或 `CACHE_UPLOAD_FAILED`，DataHub 主应用仍可启动，
   原始 MinIO 下载继续可用。

正式 Bucket 在测试 Bucket 全绿且取得独立发布授权前不得接触。
