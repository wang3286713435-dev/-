# 清空清单的有界磁盘分页存储

这是用户已授权的空平台交付中，大规模清单捕获的内部实现，不改变产品或删除范围。main 负责清空协议；root 只负责新增 `scripts/ops/empty-platform-reset/page-store.mjs` 与对应测试。

当前正式库约五千万行，现有全量数组不能使用。选择逐页文件与顺序索引，而非提高数组上限或建立另一套业务数据库。模块不连接 MySQL/MinIO，不计算项目归属，不授权或执行删除。

接口：

- `createPageStore({directory,binding,limits})`：目录必须不存在，父目录已存在且路径规范；创建私有目录，绑定来源/结构等调用者提供的固定证据。
- `appendPage({stream,cursor,nextCursor,complete,rows})`：同步串行写一个有界页。每个 stream 从 null 游标开始，以 complete 结束，前后游标必须连续。行是已有 SQL 编码的 string/null 数组。
- `seal()`：所有 stream 完成后写最终封存摘要。未封存或失败的存储不可读取，不自动修复或续写。
- `openSealedPageStore({directory,expectedSealDigest,expectedBinding,limits})`：调用者必须持有封存摘要与绑定。`pages()` 逐页异步读取并核验索引链、页摘要、分页顺序与最终计数。消费者必须遍历完成才算整份清单验证通过；模块不提供“开始读取即全量可信”的标志。
- `reader.verify()`：完整遍历后才返回 `verified:true` 和计数，仍固定 `executionAuthorized:false`。仅提前退出 `pages()` 不产生全量通过回执。

约束：文件 0600、目录 0700、同属当前用户；拒绝符号链接、硬链接与目录身份变化；不覆盖已有内容。页与索引 fsync 后才返回，封存前同步目录。索引逐条落盘，不把所有描述符留在内存。单行、单页、页数、stream 数量、总字节显式有界；写入前检查实际卷剩余空间及保留额度。读方采用自身上限，不能相信磁盘文件声明的巨大限制。

写入或校验失败保留现场并拒绝继续。无全量自动扫描、删除、隐式路径或凭证读取。页内暂存上限受配置限制，不能把这个模块的完成等同于五千万行归属计算、恢复验证或正式清空已完成。

验证顺序：先证明跨页往返及摘要绑定；再补未封存、内容/索引篡改、游标断裂、超限与磁盘不足、路径替换及重复消费的测试。全部使用本次自建临时目录。main 接入后另验真实规模、全量终末校验与恢复协议。

## 接入与验证记录

`binding` 建议包含 `runId/serverUuid/schemaDigest/policyDigest/barrierBindingDigest/sourceKind`，由 main 提供真实绑定，本模块不从默认配置推断。当前字段值限制为有界字符串。每页 cursor 为字符串数组或 null，与现有 SDK 编码适配；完整游标循环检测、数据库排序/唯一性和来源是否漏页由 provider 证明，本模块只证明已捕获页之间连续。

默认总存储上限 256 MiB、单页 8 MiB、单行 1 MiB、1,000,000 页、512 个 stream，保留磁盘余量 64 MiB；正式流程须显式提供审核后的限额和存储预算，默认值不代表正式规模配置。`totalBytes` 是页和索引的合计，限制检查另计封存文件；磁盘保留是写入时的停止线，不是完整恢复容量证明。模块不自动删除半成品、不自动恢复失败写入。

验证命令：`node --max-old-space-size=32 --test scripts/ops/empty-platform-reset/page-store.test.mjs`，8/8 PASS。第 8 项实际写入并完整校验 256 页、131,072 行，总字节超过 32 MiB，V8 老生代堆上限设为 32 MiB，约 5.1 秒；这不是进程总内存上限，也不是五千万行性能验收。所有测试临时目录在结束时清理，未访问正式数据库、MinIO 或 NAS。

main 接入后仍须补齐磁盘上的归属关联、物理对象精确核实、每批局部重验、触发器适配、完整备份及恢复、最终正式空平台核对。不能用本模块测试替代上述验收。
