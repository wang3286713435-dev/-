# NAS 全文件内容类型提示组件

实现位置：`backend/delivery-data-steward/src/main/java/com/zhuoyu/delivery/datasteward/nas/intake/content/NasProjectContentTypeDetector.java`；对应测试在同名 test 包。纯 Java 组件，无 Spring 自动注册、无新增依赖、无文件写入或容器解包。

## 调用与边界

```java
var detector = new NasProjectContentTypeDetector();
var hint = detector.detectPrefix(capturedPrefix, declaredSize);
// 或 detector.detect(callerOwnedInputStream, declaredSize)
// hint.contentType(), hint.empty(), hint.archiveOnly()
```

`detectPrefix` 要求恰好 `min(declaredSize, 8192)` 字节，不保留/修改数组。调用方负责保证 prefix 和 size 来自同一已固定的源文件代际。`detect` 消费最多 8192 字节；对小于等于 8192 字节的文件多读一次 EOF 探测，最多 8193 字节，并拒绝可观察到的长度不一致。大文件的完整长度、后续内容、哈希与安全状态仍由后续全量读取链验证。流不关闭、不回退，后续上传/哈希必须自行回放前缀或使用已经捕获的 prefix。字节上限不代表任意阻塞 InputStream 的时间上限，调用方仍负责受控源读取与取消。

没有 filename 参数，不会按扩展名拒收或猜测 Office ZIP 类型。PDF、PNG、JPEG、GIF、WebP、TIFF 仅按文件头提示；ZIP、SQLite、gzip、7z、RAR 仅识别签名、不解析。未知二进制、未知/无扩展名、OSGB 等仍可入库，未识别内容返回 `application/octet-stream`。普通严格 UTF-8 前缀返回 `text/plain`；前缀正好截断中文/emoji 多字节字符而文件仍有后续字节时可保留文本提示，真实 EOF 的不完整 UTF-8 或前缀内非法序列返回二进制。不对完整大文件声明 UTF-8 编码。

`archiveOnly=true` 是附加的“禁止执行或嵌入原件”策略提示，不是拒绝归档/授权下载。ELF、MZ、Mach-O、shebang、可靠开头的 HTML/SVG/script/XML，以及未知二进制、归档/数据库签名会返回 true；活跃文本仍使用 `text/plain`，不会返回 HTML/SVG/JavaScript 等可执行 MIME。普通图片/PDF/纯文本/0B 为 false。**false 不代表 SAFE，也不批准预览。** 所有文件均需主链全量哈希、AV 扫描和受控渲染发布判断；原件下载处 attachment 与防嗅探策略由集成方负责。前缀提示不保证文件结构有效、无恶意内容或识别全部脚本/多格式混合文件。

0B 返回 `application/octet-stream, empty=true, archiveOnly=false`。BOM-only 文件仍非空。异常声明 size<0、prefix 长度不符为参数错误；stream 读取到的字节与可检查长度不符为 `IOException("NAS_CONTENT_SIZE_MISMATCH")`。

## 验证证据

全部操作仅使用临时文件和内存流，未读取正式 NAS、未访问 DB/MinIO、未启动 Worker，未验证平台上传/发布/预览可用性。

证据目录：`/Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102/content-type-detector`。

可复验命令：

```sh
python3 /Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102/content-type-detector/run.py
```

独立 JDK 21 javac + JUnit Jupiter 5.10.5 / Platform 1.10.5 编译执行，不写 Maven target、不改 pom。`RunContentTests.java` 和 `run.py` 在证据目录。`red.log` 为 stub 实现的 11/11 失败；`green.log` 为 11/11 通过。`green-attempt1.log` 保留首次实现后 10/11：测试流违反 InputStream 对零长度读取须返回 0 的约定；修正测试流后通过，生产读取仍使用有界 `readNBytes`。

测试包含：0B、单字节、BOM/中文/emoji、非法 UTF-8/二进制控制字符、常见 magic、真实临时文件的伪后缀/无扩展/BAK/DB/OSGB、UTF-8 截断边界、Long.MAX_VALUE 声明只消费 8192 字节且不解包/关闭、大小声明异常、小文件 EOF、执行文件及活跃文本策略。

本交付只提供内容类型提示组件；专用 AV、对象化 Worker、源版本核验与主线接入由各自所有者继续实现。
