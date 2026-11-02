# Mac 原生目录读取适配交接

日期：2026-11-02。状态：独立实现和真实 Mac 临时目录验证通过；没有访问正式 NAS、数据库或 MinIO，没有上传、删除业务文件、启动正式 Worker。没有修改旧 H1/G 读取器、初始化模块、SQL、DTO、OpenAPI、pom。尚未声明正式 SMB 挂载可用。

## 新增文件与接线

- `scripts/ops/native/nas-project-inventory.py`：只读、每次一个目录页的固定私有协议。
- `scripts/dev/nas-project-inventory.test.py`：真实本机文件系统测试。
- `nas/intake/inventory/PythonPinnedDirectoryPort.java` 及同包测试：实现 `PinnedDirectoryPort`，与 `ResumableNasInventoryReader` 和 `InventoryCheckpointCodec` 配合。

本机 Java 21 的目录流不提供 `SecureDirectoryStream`，本适配使用 Python 标准库的 `os.open(dir_fd=…, O_DIRECTORY|O_NOFOLLOW)`、`fstat`、`stat(...,follow_symlinks=False)`、`scandir(fd)`。没有普通 `File.listFiles` 或跟随链接的降级路径。

main 在应用组合处显式构造 `new PythonPinnedDirectoryPort(objectMapper, helperPath, helperSha256, pythonPath, pythonSha256, timeout)`，再传给 reader。这个类没有自动 `@Component` 注册，也没有自行启用调度。六个参数必须来自受信任的部署配置；不得允许 HTTP 请求传 helper、解释器、根路径或 cursor。仅依赖仓库已有 Jackson/JDK 21/Python 3 标准库，无新 Maven 包。

当前 helper SHA256：`d162140216e226e29a5955a7388faf560f87c4bbed64d8c347e5758dda8672b7`。验证宿主为 Darwin arm64、Python 3.9.6，解释器真实路径 `/Library/Developer/CommandLineTools/Library/Frameworks/Python3.framework/Versions/3.9/bin/python3.9`，SHA256 `0bd93edaf7552f46edeb6bda6ad5388982d9b45e85c2b5c84e730a5eaadac76d`。这些是本次宿主证据，不是跨机器默认配置；部署时重新确定本机受信任路径和 hash。

代码文件必须为规范化绝对真实路径、普通文件、不可被 group/other 写入；解释器还须可执行。每次读取复核两个 hash，以 `ProcessBuilder` 的独立参数运行 `-I -S -c <已经校验的helper字节>`，清空环境、丢弃 stderr、用私有 stdin JSON 传请求。使用已校验源码字节，避免校验后再从可能变动的 helper 路径加载。错误仅为固定 reason，不把源路径、文件名或 Python 异常正文发往产品界面。

## 与已准入身份的衔接

F1 的 `authorityIdentity/rootIdentity` 是 `SHA256("nas-root-v1\0" + parent + "\0" + Java fileKey + "\0" + creationTime Instant)`，不是简单的 dev/inode。Java 在读取前后复核该完整算法及准入的 FileStore name/type，不修改既有身份。

Python 3.9 的 Mac birthtime 浮点不能无损重建 Java 纳秒 Instant。因此 Java 从**同一次** `BasicFileAttributes` 的 fileKey 解析 dev/inode，在确认 F1 digest 后把它们绑定到私有请求；不使用第二次 stat 拼接可能混杂的身份。helper 逐级打开 authority/root 并验证真实 fd 的 dev/inode、同设备约束，再回传已验证的 admission digest。最后 Java 再核对完整 F1 身份。

后代条目使用本轮专用 `SHA256("nas-intake-node-v1\0" + rootIdentity + "\0" + dev + "\0" + inode)`；它不是 assetUuid、fileId 或持久业务编码。父页目录 Node 与随后目录页 stamp 使用同算法，mtime 保持秒+纳秒精度。

## 有界行为和失败语义

- 页最多 500 项、每目录最多配置的 1,000,000 个孩子、相对深度最多 128；main 默认 reader 深度 128、目录条数 100,000。普通文件不按扩展名过滤，0B 保留，空目录可读。系统文件/锁文件/符号链接的排除原因由 reader 统一处理。
- 保留至多 page limit 个名字的最大堆，不装完整目录；UTF-16BE 排序与 Java `String.compareTo` 一致。每页仍需读取整个直属目录元数据，时间为 O(目录项数)，不是操作系统 seek-offset 游标。
- 全直属目录摘要是 metadata SHA256 的有界模加总再加条数进行 SHA256，顺序无关，并覆盖名称、类型、dev/inode、mode、大小、mtime、ctime。目录变化/祖先变化/路径绑定变化均不能生成“完整”页。
- 所有打开的目录绑定在读后重新检查；目录 fd 的 identity/mtime/ctime 也前后校验。真实目录替换及短暂换链再恢复都在测试中被拒绝；从不读取外部链接目标内容。
- 请求上限 1 MiB，响应上限 2 MiB，helper 源码上限 128 KiB，解释器 hash 输入上限 64 MiB。stdin 读取之前有 60 秒 alarm，之后缩短到本次整数秒上限；Java 总 deadline 可设置 `(0,60s]`，覆盖验证、stdin、stdout、退出及后置验证的调用方等待。
- 整个读取放在静态专用最多 2 执行槽、`SynchronousQueue` 无排队的执行器。JVM 的 NAS stat 若不能被中断，调用者仍按 deadline 返回；该任务占槽直到实际退出，新请求快速 `SOURCE_UNAVAILABLE`，不会无限补线程。
- native 子进程收到 kill 请求后仍可能未退出。执行槽继续保留到其实际 exit，不把 `destroyForcibly()` 当作完成；调用方已受外层 deadline 保护。因此至多两个挂起读取/子进程，恢复 NAS 后可释放槽。这不是宣称能强杀内核中不可终止的 NAS I/O。
- helper 故障、无权限、身份变化、数量上限、协议不完整/尾随 token 或超时都是失败；不返回空目录或假 `exhausted=true`。只有验证成功的 JSON page 才交给 reader。

两遍相同扫描结果不是全树原子快照，也不证明文件正文未变。上传/发布仍必须执行 main 的逐文件稳定读取、内容安全检查和完整校验。页输出及下一 cursor 必须由调用方原子落库；不要只保存 cursor 丢弃该页数据。

## 验证与复现

所有证据在 `/Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102/`，均为临时隔离目录。

- Python 12项通过，命令：`/usr/bin/python3 scripts/dev/nas-project-inventory.test.py`。初始 red：`inventory-native-python-red.log`；最终：`inventory-native-python-final.log`。
- Java 9项通过，独立编译命令：`python3 /Users/vc/.zhuoyu-delivery/acceptance/project-file-manager-20261102/inventory-native-java/run.py`。它以 JDK 21 编译本包源文件和测试到证据目录，以现有 Jackson 2.17.2、JUnit Jupiter 5.10.5/Platform 1.10.5、OpenTest4J 1.3.0、ApiGuardian 1.1.2 运行，不改 Maven target/pom。
- 该独立脚本最终扩为整个新 package：17项 reader + 9项 adapter 共26项通过，见 `inventory-native-package-final.log`；9项适配器独立最终记录为 `inventory-native-java-final.log`。这仍不是完整后端 Maven 回归。
- 初始 Java red/green：`inventory-native-java-red.log`、`inventory-native-java-green.log`；尾随成功 JSON 回归 red：`inventory-native-java-trailing-red.log`；进程未退出却释放执行槽回归 red：`inventory-native-process-slot-red.log`（预期2却spawn3），修复后最终9项：`inventory-native-process-slot-green.log`。
- Java 真实整合场景包含 reader→native helper→两遍遍历→每步私有 codec 落盘→新 reader/adapter/helper 继续，page size=2，最终14条且无重复：7文件/12字节/3目录/4明确排除。包含未知后缀、无后缀、`.db`、0B、空目录、中文/emoji/高位BMP排序；另一真实桥接夹具另含`.bak`。
- 另覆盖读中目录变化、已打开中间目录换成另一个真实目录、短暂换链后恢复、root替换、错误准入/祖先、目录上限、长名、跨进程分页、helper hash不符、输出上限、超时、两槽卡住后快速拒绝以及槽释放后恢复。

模块 Maven 测试可传 `-Dnative.inventory.helper=<仓库脚本绝对路径> -Dnative.inventory.python=<受信任Python绝对路径>`；测试未配置 helper 时会沿当前测试目录向上查仓库脚本，Mac 选择 CLT Python、其他系统回退 `/usr/bin/python3`。测试环境须安装 Python 并支持所需 POSIX primitives；本次实际验证只在当前 Mac 完成，未宣称 Linux、正式 SMB 或整条 Worker 发布链已验收。

root 随后在实际 Maven reactor 完成联合复验：`./mvnw -o -pl delivery-data-steward -am -Dtest=ResumableNasInventoryReaderTest,PythonPinnedDirectoryPortTest -Dsurefire.failIfNoSpecifiedTests=false test`，26项通过、0失败、0错误、0跳过。日志为 `inventory-combined-maven.log`，验证了仓库实际依赖下的编译与真实 Mac 目录桥接；没有启动应用服务。
