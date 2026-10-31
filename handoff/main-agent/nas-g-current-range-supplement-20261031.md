# G/C2 当前入口与固定 Range 补充证据

日期：2026-10-31。结论：**SUPPLEMENTARY_READ_EVIDENCE_PASS / NOT_RELEASED**。

## 来源与范围

产品保持83cd7b7，已冻结G归档分支仍4404c110；没有修改后端、迁移、DTO或已封JAR。
使用同一制品：

`/Users/vc/.zhuoyu-delivery/acceptance/nas-generation-recovery-20261031/artifacts/g-maintenance-2bc93a32/delivery-app.jar`

SHA：`2bc93a320337f9297cc81efec8e607eda3781219c8dc18d352b43f71ab70d63e`。

补充脚本提交：`8213f27988c600f9188d50b0ed7863b4975b316d`，分支
`codex/nas-g-current-range-evidence-20261031`。仅修改隔离脚本并增加切片断言/测试。
脚本SHA `1a7534e22ab4de0602a416a07217ba124c743ea8101169c18a518388ca564bb1`；
断言模块SHA `f01da35218e7892e5daf0ffd1799067ef312a15ff2523f746297ae66d3ec2094`。
断言单测3/3，包含“206且长度正确但内容错误”和“内容正确但Content-Range错误/200回退”负例。

独立复核旧证据的范围限制保持有效，报告SHA
`63c8352199c8f5f00fd93c54d2551aefd7d81f8073def469d8374064265decf9`。
此次只补其中两项，不回写原四链结果，也不重跑三条故障链。

## 实际执行与封包

证据目录：`/Users/vc/.zhuoyu-delivery/acceptance/nas-publication-1793407697592-d347ed/evidence/`。
清单：`read-supplement-manifest.json`，SHA
`011658afe3ec816504622c543a849bcd24176a163b2f1bcc118f49ad0dfeb014`。
清单绑定26份文件及其大小/SHA，文件与清单已置0400；各执行代码快照亦保留。

MySQL8.4、独立MinIO/ClamAV、18184，只使用合成PDF字节夹具，不是正式工程PDF，
不声称这些极小夹具可用于渲染验收。测试账号为隔离公司员工/项目管理角色，不是最低权限角色。
父进程实收子进程exitCode=0、signal=null，保存在`outer-execution.json`。
执行窗口为北京时间2026-10-31 08:48:17至08:49:07；只运行一条正常链，8组PASS。
8组含重复的基础正链，不与旧16组相加冒称24项独立新增能力。

## 新增的读取证明

固定入口：`POST /api/data-steward/file-delivery/projects/505/files/800001/revisions/{fixtureOpaqueRevision}/download-decisions`。
当前入口：`POST /api/data-steward/file-delivery/projects/505/files/800001/download-decisions`。
以上505/800001/800001/800002均为本批独立库夹具身份，非正式项目/文件实读。

| 入口 | 夹具版本 | 完整响应 | Range响应 |
| --- | --- | --- | --- |
| fixed-800001 | V1 | 200，46B，逐字节等于旧夹具 | 206，16B，Content-Range=bytes 17-32/46 |
| fixed-800002 | V2 | 200，67B，逐字节等于新夹具 | 206，16B，Content-Range=bytes 17-32/67 |
| current | 指针800002 | 200，67B，逐字节等于新夹具 | 206，16B，Content-Range=bytes 17-32/67 |

V1完整SHA `455c4152d658288c1975ea66295218c6a2794115fc9b4ad35cff5099efaf783a`；
V2/current完整SHA `564dfd6e0bb2c4dba8f16bb12ff3e3aeca0bac8864cabc5878c65958258cd791`。
旧/新版本及对应17..32切片不同；不仅校验相同PDF前缀或长度。

每条读取保存expected/actual完整字节、expected/actual切片，以及直接取自响应的
Content-Length/Content-Range等指定头值、状态、摘要。它们不是完整TCP线缆抓包。
文件名为`read-{fixed-800001|fixed-800002|current}-*.bin`及对应JSON。
只保存下载URL摘要，不保存访问票据原值。`current-pointer.json`保存当时独立库的当前指针。
客户端统计响应正文总计228B；此数字不是NAS/MinIO端到端总I/O计量。

## 清理与边界

`cleanup.json`证明自有容器、私密配置/凭据/夹具已清理、18184释放。
正式前后PID72572，ps命令SHA均为
`783638c9c7e0af386ecb7699e858f1f75738a4742fab8c39d3a79697a9357341`，health断言UP。
未切正式8080、未迁正式库、未读取/写入正式NAS/对象存储、未改BIM/Windows/18443/18444。
不据此宣称后台业务全局静止。

原始`runtime-openapi.json`已补保存，实SHA为
`e6017d8453c55edac333adcab0b71ece2b3dc5cd7e659ae11468802f4d671e5d`，生成契约检查通过。
这不追溯解释旧四链出现两个原始JSON哈希的原因，也不证明所有启动文档字节相同。

本条业务链仍在工作/下载完成后DRAIN；**没有新增业务流在途排空证明**。
G32中的真实TCP合成流、H2事务、独立JVM锁等仍是各自窄证据，不能拼接成该业务证明。
如后续要宣称业务在途排空，应另以受控业务流持有、DRAIN等待、真实close归零补证。
旧I/L桥仍NO_FORMAL_GO；本次不是发布、正式正文修复或管理员网络变更授权。
