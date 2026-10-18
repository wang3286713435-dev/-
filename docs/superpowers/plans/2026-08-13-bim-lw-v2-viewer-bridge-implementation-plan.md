# BIM-LW V2 三端 Viewer 接线实施计划

## 批次边界

基线 `main@8d3a37a8`，新迁移占用执行时首个空闲号（当前为 V96）。不改 V67-V95，不操作正式 8080、数据库或 MinIO，不开启任何 BIM Worker/Retry/Gateway/Submission。

## 提交 1：规格与计划

- 冻结 V2 READY 权威关系、三端会话隔离、Range 和旧链回退边界。
- 记录 stale remote binding 的受控维护语义。

## 提交 2：合同与 V96

先写失败测试，再实现：

- 扩展共享 Viewer DTO、route builder 和 OpenAPI gate。
- 新增 launch/session 表、复合外键、摘要唯一键、状态与过期约束。
- fresh 与 V95 升级测试。

## 提交 3：READY 解析与对象读取

先写失败测试，再实现：

- 一个查询同时锁定项目、模型、revision、源对象版本、READY pointer 和 artifact set。
- 精确验证 8 个 VERIFIED 槽位、manifest、projection header/digest 和存储对象状态。
- 根据 artifact handle 解析对象，Range 通过 `StorageService.openStoredObjectRange` 下推 SDK。
- 任何 V2 记录不完整时拒绝旧链回退。

## 提交 4：启动码、会话和三端门面

先写失败测试，再实现：

- 60 秒一次性启动码，消费后立即失效。
- session 绑定 user/project/model/file/revision/source object/artifact set。
- DataHub Bearer、Collab workspace Cookie、小程序移动 token 各自验权后签发；Viewer 只使用请求头中的短期 session，小程序 WebView 不携带移动长期 token。
- 每次目录、构件和 Range 请求重新验权及 READY 指针。

## 提交 5：remote binding 生命周期

先写失败测试，再实现：

- 精确锁定 terminal attempt 和 expired ACTIVE binding。
- 幂等改为 REVOKED，记录固定 reason code。
- 非终态、未过期、并发更新和身份漂移关闭失败。

## 提交 6：Viewer 候选

- 集成 `d4a6ab58` 的爆炸稳定性修复。
- 集成 `be34e334` 的构件级滚轮缩放、动态 near/far 裁剪面与诊断计数。
- 使用 V2 artifact 目录和 session，不内嵌物理存储坐标。
- 保留模型交互、资源释放和按需加载测试。

## 验证

1. 聚焦单测按 red -> green 顺序执行。
2. MySQL 8.4 fresh V1->V96、V95->V96，重复启动校验。
3. delivery-shared、visualization-adapter、collaboration、mobile、app 全 Reactor clean package。
4. 18184 + 隔离数据库/MinIO：启动码、三端会话、8+1、Range 206/416、撤权、跨项目、revision/READY 漂移、对象回收。
5. 精确首模型只读读取；不新增 job/attempt/READY，不写正式产物。
6. 输出候选 SHA、JAR SHA、迁移 SHA、隔离报告和正式发布剩余门禁。
