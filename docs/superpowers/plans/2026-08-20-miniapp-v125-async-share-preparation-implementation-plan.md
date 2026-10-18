# 微信小程序 V1.2.5 异步分享链接实施计划

- 日期：2026-08-20
- 批次：`MINIAPP-V125-ASYNC-SHARE`
- 状态：最终书面规格已确认，进入测试先行实施
- 设计提交：`842e517d`
- 设计文档：`docs/superpowers/specs/2026-08-20-miniapp-v125-async-share-link-design.md`

当前环境没有 `writing-plans` 技能，本文件按仓库既有计划格式提供等价的任务、依赖、文件所有权和验收门禁。

## 一、目标

实现以下闭环：

```text
小程序点击生成链接
→ 立即得到链接和提取码
→ 分享状态为 PENDING_CACHE
→ 公司 Worker 后台上传 COS
→ 分享者与公开接收页读取真实进度
→ READY 后自动激活并开始计算有效期
→ 接收者输入提取码并高速下载
```

同时修复微信真机没有浏览器全局 `crypto` 时生成分享链接崩溃的问题。

## 二、文件所有权

| 所有者 | 允许修改 | 禁止修改 |
|---|---|---|
| `MINIAPP_OWNER` | `miniapp/**`、本分支计划和规格 | Flyway、正式 8080、正式配置 |
| `MAIN_CONTRACT_OWNER` | `delivery-shared/**`、OpenAPI、`packages/platform-contracts/**` | 小程序页面 |
| `MAIN_FILE_DELIVERY_OWNER` | 分享、缓存、Worker、通知和必要迁移 | 微信体验版上传 |
| `MAIN_PUBLIC_UI_OWNER` | DataHub 公开下载页 | 小程序业务页面 |
| `MAIN_RELEASE_OWNER` | 统一 JAR、迁移、正式配置和回滚 | 未验收客户端候选 |

本分支不得合并整段 main 历史；共享契约只同步 main 明确允许的窄提交。

## 三、依赖图

```mermaid
flowchart LR
    ID["MINI-ID 客户端请求编号"] --> PORT["MINI-PORT 准备中分享契约"]
    PORT --> FLOW["MINI-FLOW 立即生成链接"]
    FLOW --> PANEL["MINI-PANEL 进度与失败交互"]
    CONTRACT["MAIN-CONTRACT 公开进度 DTO"] --> PUBLIC["MAIN-PUBLIC 公开进度页"]
    BACKEND["MAIN-BACKEND 激活、超时与重试"] --> PUBLIC
    PANEL --> QA["QA 自动化与微信构建"]
    PUBLIC --> QA
    QA --> REAL["REAL 真机与真实 COS 验收"]
```

## 四、小程序任务

### MINI-ID：平台无关请求编号

负责文件：

- 新增 `miniapp/src/services/client-request-id.ts`
- 新增 `miniapp/src/services/client-request-id.test.ts`
- 修改 `miniapp/src/pages/tabs/files.vue`

TDD 顺序：

1. 写一个测试，在 `globalThis.crypto` 不存在时生成非空、带前缀、连续调用不重复的编号；先观察失败。
2. 实现时间、页面内计数器和随机片段组合的请求编号。
3. 将下载和分享幂等键统一切换到该帮助函数。
4. 静态检查 `files.vue` 不再直接访问 `crypto`。

### MINI-PORT：允许准备中固定版本生成分享

负责文件：

- `miniapp/src/api/mobile-file-delivery-port.ts`
- `miniapp/src/api/mobile-file-delivery-port.test.ts`

TDD 顺序：

1. 新增 `QUEUED` 准备状态解析分享的失败测试。
2. 将“必须 READY”调整为“准备绑定有效且具有固定 revision/checksum，且不是 FAILED/CANCELLED”。
3. 校验返回分享的固定版本、项目和文件身份。
4. `ACTIVE` 必须绑定 READY 缓存；`PENDING_CACHE` 允许绑定 QUEUED/UPLOADING/VERIFYING 等准备状态。

### MINI-FLOW：立即创建或复用分享

负责文件：

- `miniapp/src/pages/tabs/files.vue`
- `miniapp/src/pages/tabs/files-unified-integration.test.ts`

TDD 顺序：

1. 新增打开高速分享后不等待 READY 即可解析已有有效分享的测试。
2. 新增创建动作允许 PREPARING/WAITING 的测试。
3. 保持准备轮询；创建成功后不得停止后台进度显示。
4. 同一固定版本继续复用同一个幂等键；撤销或版本变化后清除。
5. 项目、详情或页面切换后迟到结果不得覆盖当前文件。

### MINI-PANEL：准备中链接与状态文案

负责文件：

- `miniapp/src/components/file-manager/HighSpeedSharePanel.vue`
- `miniapp/src/components/file-manager/HighSpeedSharePanel.test.ts`
- `miniapp/src/domain/file-delivery/file-delivery-view.ts`
- 对应领域测试

TDD 顺序：

1. 新增准备中可显示策略和创建按钮的测试。
2. 创建成功后同时显示链接、提取码和当前真实准备状态。
3. READY 前文案明确“链接已生成，文件正在后台准备”。
4. 失败时保留链接摘要并显示重试准备；重试动作等待 main 契约后接线。
5. 所有按钮保持既有触控尺寸和居中规范。

## 五、main 任务

### MAIN-CONTRACT：公开进度契约

扩展公开分享摘要：

```text
cacheState
uploadedBytes
totalBytes
progressPercent
lastProgressAt
activatedAt
```

要求 Java DTO、OpenAPI、TypeScript 生成物和漂移测试一致。公开摘要不得返回项目、路径、对象键或内部 ID。

### MAIN-BACKEND：激活、截止和重试

1. `shares:resolve` 允许缓存未 READY 时返回 `PENDING_CACHE`。
2. 保存用户选择的有效天数、24 小时准备截止时间和实际激活时间。
3. Worker 完整性校验通过后原子执行 `PENDING_CACHE → ACTIVE` 并计算 `expiresAt`。
4. 准备失败后允许原创建者复用原分享重试。
5. 同一固定版本并发请求只能有一个分享和一个缓存任务。
6. READY 前下载签发返回 409，不扣下载次数。
7. 准备完成或失败写入站内通知。

### MAIN-PUBLIC：公开页进度

负责 DataHub 的 `PublicFileSharePage.vue`：

- 排队不虚构百分比；
- 上传显示真实字节和百分比；
- 校验显示阶段；
- 页面可见时按 3 秒、两分钟后 10 秒轮询；
- 页面隐藏时停止；
- READY 后开放提取码验证；
- 查询只读数据库，不访问 COS 数据面。

## 六、验证门禁

### 小程序自动化

```bash
cd miniapp
pnpm test
pnpm typecheck
pnpm build:weixin
```

重点断言：

- 无全局 `crypto`；
- 连续请求编号唯一；
- QUEUED/UPLOADING/VERIFYING 可以创建 PENDING 分享；
- FAILED/CANCELLED 不创建；
- READY 前仍持续轮询；
- 项目或文件切换后迟到结果失效。

### main 隔离验收

- fresh 数据库和当前正式结构升级；
- 18184 统一 JAR；
- 隔离 COS 冷文件；
- 并发十次只产生一个分享和缓存；
- 公开进度不访问 COS 数据面；
- READY 前 409 且次数不变；
- READY 后有效期从激活时间开始；
- 失败重试保持同一链接和提取码；
- 撤权、撤销、回收、版本变化关闭失败。

### 真机验收

1. 微信真机为冷文件立即生成链接。
2. 关闭小程序后 Worker 继续上传。
3. 微信内置浏览器显示真实进度并自动切换为可下载。
4. 正确提取码通过 COS 完成下载。
5. 刷新和失败下载不扣次数。
6. 状态轮询不产生 COS 下行费用。

## 七、交付顺序

1. 本分支完成 `MINI-ID`、`MINI-PORT`、`MINI-FLOW` 和可由当前契约支持的 `MINI-PANEL`。
2. 形成精确小程序候选提交和 main 一次性交接说明。
3. main 完成契约、后端、公开页和迁移并返回窄契约提交。
4. 本分支同步契约，完成剩余进度/重试接线和微信构建。
5. main 隔离裁决、受控发布；本分支上传体验版。
6. 用户完成真实冷文件验收后，才进入正式小程序审核或发布。
