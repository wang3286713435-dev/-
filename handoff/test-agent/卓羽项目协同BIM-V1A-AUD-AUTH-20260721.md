# 卓羽项目协同 BIM-V1A 权限与零暴露静态审计

审计日期：2026-07-21

审计基线：`main@65be324ce2a6de49459cec1d1bd85d55c53df2b3`

结论：`STATIC_AUDIT_COMPLETE_RUNTIME_FIXTURE_PENDING`

正式发布：`NOT_STARTED`

## 1. 审计边界

本次只读检查协同 workspace、项目角色、Core 项目权限、新路由安全白名单、经营 DTO 和 409 错误返回能力。未连接或修改任何数据库，未启停端口，未改动正式 `8080`、Nginx 或部署目录。

## 2. 已具备的安全基线

- `WorkspaceAccessService` 可实时检查 ACTIVE 公司账号、Core 项目访问权、ACTIVE 协同空间、内部成员 reconcile、成员 `authVersion`、动作权限和资源项目。
- 新 `PARTICIPANT` 候选只取得当前项目的文件查看/预览/下载和模型查看/下载/新增/上传新版本能力。
- `EXTERNAL_PARTICIPANT` 默认角色没有 FILE 或 BIM 权限，符合本批外部成员默认不访问资产的裁决。
- 工作区 token 按标签页和项目存储，不从 URL 或全局 `localStorage` 推断当前项目。

## 3. 已确认缺口

### A1：统一 workspace 门禁尚未完成全业务生产接线

审计后新增的工程树门面候选已直接复用 `WorkspaceAccessService`，并有跨项目节点失败关闭测试；但由于共享 `EngineeringTreeGateway` 尚未提供，该路由在当前运行时会条件关闭。文件、模型和经营门面也仍未生产接线；在路由级跨项目、撤权和资源归属负向测试全部通过前，`COLLAB-ACCESS` 不能标记为 DONE。

### A2：自定义角色可以绕过“负责人专属”语义（候选代码已阻断）

基线实现只禁止自定义角色包含 `TEAM:MANAGE`，仍可配置：

- `BUSINESS:VIEW`
- `BUSINESS:EDIT`
- `BIM:MOVE_NODE`
- `BIM:ARCHIVE`
- `BIM:RESTORE`

审计后候选代码已完成两层保护：禁止上述动作进入自定义角色；`ProjectOwnerActionGuard` 二次确认协同 `PROJECT_OWNER` 与 Core `PROJECT_ADMIN` 同时有效。新建、更新和分配路径已阻断继续扩散，但历史已配错的角色仍需由 main 在 V57 候选库精确 reconcile。

### A3：现有经营响应不符合“字段零暴露”

当前 `ProjectBusinessProfileResponse` 是单一完整 DTO，内含 `budgetAmount`、`contractAmount`、`receivedAmount`、`contractClientName`、`businessRemark` 等经营字段。共享服务对普通员工只把值置为 `null`，字段名仍可进入原始 JSON。

本批不能继续复用该完整 DTO 后再由前端隐藏。main 必须提供负责人专用经营 DTO，协同经营路由对非负责人直接返回 403，不读取完整经营资料。

### A4：共享错误包暂不能携带 409 最新数据

当前 `BusinessException` 只包含 `code/message/status`，`GlobalExceptionHandler` 总是返回 `ApiResponse<Void>`，错误的 `data` 固定为 `null`。因此 `COLLAB_BUSINESS_VERSION_CONFLICT` 无法按已确认契约返回 `LATEST_BUSINESS_PROFILE`。

该能力属于 main 共享错误契约，应用窄提交增加类型化错误数据，不能由协同分支直接修改 `delivery-shared` 全局错误处理。

### A5：新协同路由与上传头尚未进入 Core 精确白名单

`SecurityConfig` 只放行已有的协同路由。工程树、文件、模型、上传、版本和经营路径尚未精确列入，CORS 也只允许 `X-Collaboration-Session`，还没有 `X-Collaboration-Upload-Ticket`。

Core 后续必须逐路径精确加入，禁止使用 `/api/collaboration/**` 粗放通配。上传头只用于 content PUT，不是第三种身份凭证。

### A6：前端金额仍使用 JavaScript `number`

`collaboration-frontend/src/types/business.ts` 当前把预算、合同额和已回款声明为 `number`。在 main 冻结 BigDecimal 精确序列化前，不应接真实编辑页，以免大金额或小数精度丢失。

## 4. CONTRACT-0 必须冻结的结果

1. 五项保护动作的统一错误码和 `PROJECT_OWNER + Core PROJECT_ADMIN` 二次门禁。
2. 负责人专用经营 DTO，普通员工响应不出现经营字段名。
3. `expectedVersion/rowVersion` 并发契约与携带最新 DTO 的 409 错误包。
4. BigDecimal 金额 wire 格式；前端不可用会丢精度的 `number` 作唯一真值。
5. 新路由和 `X-Collaboration-Upload-Ticket` 的 Core/CORS 精确契约。

## 5. 状态裁决

- `AUD-AUTH`：静态审计已完成，四身份真实运行验证仍等待 `BASE-0/AUD-QA`。
- `COLLAB-PERM`：可继续协同专属 TDD 候选，V57 历史角色校正仍等待 main。
- `CONTRACT-0`：仍为 `BLOCKED`，不能因静态审计完成就宣称契约已冻结。
- 本次结论不是发布、不是 18184 合包、不是真实模型验收。
