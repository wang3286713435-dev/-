# NAS 文件修复前置维护能力：候选交接

日期：2026-10-31。裁决：**G_ISOLATION_PASS / LEGACY_BOOTSTRAP_PENDING / NOT_RELEASED**。

本批实际实现并验证 G，不等于全部正式文件已修复、原16项目全部通过员工验收，
也不等于旧 I/L 过渡桥通过。未正式发布，未执行 C3/B224/P2。

## 固定来源

工作树：`/Users/vc/.codex/worktrees/existing-project-usability-20261029/数字化交付平台`。
分支：`codex/nas-maintenance-admission-g-candidate-20261031`。
产品最终提交：`83cd7b7b5d0de81b1f94d82a6c541db0779ea301`。

在 d99c127e 设计基线上依次提交：

1. a6ee2496：核对直接用户授权，解除重复本地开发确认阻断，不扩大正式权限。
2. 62a3439f：许可、持久状态、HTTP/事务/资源生命周期、管理员控制。
3. c42d0f06：扫描、对象化、富化、云缓存、文件任务及异步监听接线。
4. 37d4c806：真实隔离维护/对象化复现实验。
5. bf6691aa：DRAIN审计失败拒新、票据/预览/ZIP失败交接关流。
6. 75fdce41：事务提交/回滚后的流责任，关闭异常不伪报QUIESCENT。
7. 9626702a：保留GET当前用户认证启动读取，写操作不放行。
8. cea6c709：隔离实测GET当前用户。
9. 83cd7b7b：重启后的旧状态回写检查、恢复异常不启动已排队工作。

未修改共享脏main或他人现场。归档文档提交位于产品提交之后。
构建时产品源码已提交，只有本设计状态说明待归档；无未提交产品补丁混入JAR。

## 制品与执行收据

- JAR：`/Users/vc/.zhuoyu-delivery/acceptance/nas-generation-recovery-20261031/artifacts/g-maintenance-2bc93a32/delivery-app.jar`，0400。
- SHA-256：`2bc93a320337f9297cc81efec8e607eda3781219c8dc18d352b43f71ab70d63e`。
- 实际隔离脚本SHA：`9a73830f543d61030238fd597d7d0a05c0bbc1d7c647007c6098825439fb245b`。
- 聚合收据：`/Users/vc/.zhuoyu-delivery/acceptance/nas-generation-recovery-20261031/evidence/g-final-isolation-summary.json`。
- 聚合收据SHA：`78c5c5a4b5e7813852cdeeb7c2f5cd541e006e2af17d4c91178602e6d7266057`。
- 无新Flyway；四次隔离fresh启动均断言现有`109:0:106`。

全后端`clean package`：**3551项，0失败/0错误，190项条件跳过**，8个含测试模块，
全部10模块BUILD SUCCESS。日志为上述evidence目录的`g-release-candidate-clean-package.log`。
维护/资源专项32/32；共享契约67/67，TypeScript检查通过。

## 四条真实隔离链

以下目录均位于`/Users/vc/.zhuoyu-delivery/acceptance/`，各自保留
`evidence/executed-harness.mjs`、result/cleanup、生成物检查及后台日志。

| 目录 | 情景 | 结果 |
| --- | --- | --- |
| nas-publication-1793406232156-6b6ed8 | 正常对象化/历史版本/当前版本/Range/权限/排空 | 7组PASS |
| nas-publication-1793406286212-6bcede | 病毒拒绝 | 3组PASS |
| nas-publication-1793406336987-a0c2b9 | ClamAV不可用拒绝 | 3组PASS |
| nas-publication-1793406417702-78a118 | 扫描后同大小/mtime源被替换拒绝 | 3组PASS |

统一JAR、MySQL8.4、独立MinIO和独立ClamAV；来源为本机私密极小夹具，不是正式NAS。
正常链验证十个并发tick仅一份任务/新revision，旧失败历史保留，普通公司测试账号
可读取新旧固定版本及Range206；该测试账号持项目管理角色，不冒充最低权限员工验收。
故障链不发布新对象/版本，旧对象与历史保留。未使用COS。

冷启动QUIESCENT拒绝扫描且不建行，SUPER_ADMIN审计恢复、角色拒绝、陈旧build拒绝、
真实worker完成后排空、再次恢复均通过。四份cleanup均证明自有容器/私密夹具已清理、
18184释放；没有保留运行中的候选环境。

`bodyBytes`只计测试读取的HTTP响应，不是NAS/MinIO全链计量，不外推正式P2的字节预算。

## 运行时契约证据边界

四次`check:generated`均通过，现有共享DTO无漂移。运行时OpenAPI原始JSON记录了两个SHA：

- `5f5219e002bf3deeeadfa6f53d1afe05ee2bb84455f802b2a6008ae8d3d15882`
- `e6017d8453c55edac333adcab0b71ece2b3dc5cd7e659ae11468802f4d671e5d`

不能把它们折成一个“统一原始JSON哈希”。本轮未保存完整OpenAPI原始JSON用于逐字段
差异归因，故没有证明该文档字节可重复性，也不凭哈希差异宣称业务契约变化。
正式前置应保存原始文档并核对；不能用这一记录代替新增接口/客户端真实验收。

## 行为与恢复边界

默认`delivery.file-maintenance.enabled=false`。显式启用时须指定私密本机目录和由启动器
校验的JAR指纹：`state-directory`、`build-sha256`。该指纹来自启动器校验，不是JAR自签。
0700目录、独立稳定0600 owner.lock、原子state.json和追加journal；不使用NAS控制目录。

控制路由为`GET /api/data-steward/file-maintenance`以及同路径`:drain`/`:resume` POST。
每次重查SUPER_ADMIN；请求绑定runId/buildSha256/expectedVersion。关闭先持久拒新，
开启先提交审计意图；授权锁覆盖实际切换。无自动恢复或abort别名，未加新前端面板。

维护窗口拒绝新业务API，包括纯元数据请求；仅精确认证/健康/控制路由及GET用户bootstrap
保留。既有权限/项目/版本校验不放宽。独立`bim-worker-gateway`不持有主应用控制目录。

父子许可、实际线程结束、事务afterCompletion和流关闭共同计数。未知提交/关闭失败/
失锁/持久化失败进入RECOVERY_REQUIRED，active=0也不允许resume。事务回滚的实际I/O
关闭在许可monitor外执行。正常提交不提前关闭调用者的流。

跨进程旧state回写须与完整、唯一、连续且摘要匹配的journal一致；缺尾/冲突失败关闭。
state+journal不是原子双文件事务；rename后未完成journal即崩溃会拒绝恢复，不自动修尾。
整体控制目录及journal同时被外部回滚不在本证明范围。10000 epoch上限只计算维护状态
转换/新owner，不按文件流量计数；达到边界关闭失败，后续归档/轮换须另做审计方案。

## 独立复核与故障证明

独审文件位于`/Users/vc/.zhuoyu-delivery/acceptance/content-stability-20261030/isolation/`：

- c42d0f0报告SHA `92882cb9d2d24ab24f2555021971d9f6e81f54e731d24549d5549e775e37e966`。
- bf6691a报告SHA `5718c23bcf5fff0f6a6b513c1939da25a6f01327d3ca846acd26ddadf4b307c5`。
- 75fdce4事务修复报告SHA `97b7b6e35c807da0becab25ac9d657f62e67905815a264c98db8f2de14cf3fb7`。
- 83cd7b7 journal报告SHA `a52ba96b973c97fed57167cc32051d7874894035aebd11b32654116b9c042cd4`。

旧两条P1及后续事务交接残留分别通过红绿反例关闭。真实Spring事务代理+H2验证提交
故障注入、REQUIRED rollback-only和成功流持有；不是MySQL发生真实故障的报告。
另有真实TCP取消、独立JVM锁竞争、状态/目录替换、旧state重启回写、异步取消等专项。
静态补审不是全部入口或最终制品的独立运行验收；完整新收据交治理会话复验。

## 正式现状与下一步

四次隔离前后正式监听PID均72572，ps命令SHA均
`783638c9c7e0af386ecb7699e858f1f75738a4742fab8c39d3a79697a9357341`，health断言UP。
仍为A读取修复服务，不是本候选。没有正式切换、迁移、NAS/MinIO/COS正文操作、
BIM/Windows/18443/18444变更；后台原有业务可能自然更新，不能宣称正式库全局静止。

旧I/L首桥未实现/未演练，因此仍**NO_FORMAL_GO**。当前`sudo -n true`要求管理员密码，
没有查询/修改生效PF规则。本机管理员只读能力检查已请求用户在系统弹窗操作，
该请求不包含正式防火墙/网关/锁表/停服或正文修复授权，密码不进入聊天。

下一步先闭合系统能力与旧版桥隔离验证，再生成唯一发布/回滚包并按精确范围推进修复。
不能复用旧68f3/990b91df制品的批准或测试来发布2bc93a32，也不能删除历史、跳过扫描、
人工清空计数或扩大BIM范围来制造“全部文件可用”。
