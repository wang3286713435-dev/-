# 卓羽项目协同 Web

这是独立部署、但与 DataHub 共用员工身份、项目权限和业务事实源的响应式 Vue 3 应用。当前 Gate A 只面向公司内部员工，提供项目概览、文件元数据、模型元数据和只读团队信息；上传、文件预览/下载、Viewer、成员管理和业务写入继续由功能开关关闭，不能把占位页面当作已上线能力。

## 开发命令

```bash
pnpm install
pnpm test
pnpm typecheck
pnpm build
pnpm dev
```

本地 Vite 固定使用 `15174`。联调固定隔离后端 `18184` 时使用：

```bash
VITE_API_PROXY_TARGET=http://127.0.0.1:18184 \
VITE_COLLABORATION_ORIGIN=http://127.0.0.1:15174 \
pnpm dev
```

`VITE_COLLABORATION_ORIGIN` 必须等于浏览器实际打开的源，不能写成后端地址，否则服务端会正确拒绝跨源启动与写请求。生产发布时由 Nginx 将 SPA 路由回退到 `index.html`，并将 `/api` 转发到统一后端。

## 身份入口

- 内部员工可以从 DataHub 通过一次性项目启动码进入，也可以使用同一公司账号直接登录协同平台，再由服务端返回本人有权访问的项目。
- 当前 Gate A 不开放外部参建方账号或邀请激活。
- `/activate` 默认不注册；未来独立批次必须同时通过后端准入并显式使用 `VITE_ENABLE_EXTERNAL_MEMBERS=true` 构建，当前生产/预发布禁止开启。
- 微信小程序使用同一员工、项目和文件事实源，但有独立的移动会话与页面适配，不复用浏览器工作区凭据。
- 企业微信登录、通知和工作台入口当前为 `DEFERRED`，默认构建不注册 `/wecom-entry` 与 `/wecom-error`。
- 未来开通企业微信后，仅在完成服务端参数配置时使用 `VITE_ENABLE_WECOM=true` 构建，即可恢复前端入口。

## 安全边界

- 启动码只从 URL fragment 读取，读取后立即清除；query 中的身份材料一律拒绝。
- 浏览器身份和项目工作区使用服务端签发的 host-only `HttpOnly` Cookie；JavaScript 不读取、存储或转发会话令牌。
- 修改请求必须携带只保存在当前页面内存中的 CSRF nonce。服务端明确返回 `COLLABORATION_CSRF_INVALID` 时，页面最多重新申请一次并重放原请求；网络错误不会自动重放。
- `sessionStorage` 只保存项目编号、项目名称、角色、目标页面和过期时间等公开路由元数据，不保存 token、CSRF nonce、文件票据或底层存储定位。
- 旧的 `X-Collaboration-Session` 入口已退役，不得由前端或代理重新注入。
- 模型与引擎地址必须与当前页面同源，界面不展示轻量化名、NAS 或真实模型路径。
- 项目内不信任浏览器提交的项目身份；每次请求均由服务端依据当前会话、成员关系和资源归属重新校验。
