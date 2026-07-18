# 卓羽项目协同 Web

这是独立于项目管理平台发布的一套响应式 Vue 3 应用。G0 已验证“项目管理平台一次性入口 → 固定项目工作区 → 项目级 Viewer”的真实纵向链路；当前 WEB-G1C 正在补齐项目大厅、团队自治和外部 Web 激活。

## 开发命令

```bash
pnpm install
pnpm test
pnpm typecheck
pnpm build
pnpm dev
```

本地 Vite 固定使用 `15174`，并将 `/api` 代理到隔离的协同后端 `http://127.0.0.1:18081`。生产发布时需由 Nginx 将 SPA 路由回退到 `index.html`，并将 `/api` 转发到协同后端。

## 身份入口

- 当前员工从项目管理平台通过一次性项目入口进入；外部参建方使用项目负责人签发的一次性 Web 激活邀请。
- 微信小程序与企业微信均为 `DEFERRED`，不属于当前 Web 发布门禁。
- 企业微信登录、通知和工作台入口当前为 `DEFERRED`，默认构建不注册 `/wecom-entry` 与 `/wecom-error`。
- 未来开通企业微信后，仅在完成服务端参数配置时使用 `VITE_ENABLE_WECOM=true` 构建，即可恢复前端入口。

## 安全边界

- 启动码和外部激活码只从 URL fragment 读取，读取后立即清除；query 中的身份材料一律拒绝。
- 每个浏览器标签页只在 `sessionStorage` 保存一个活动工作区；不使用 `localStorage`，也不复用旧的多项目令牌。
- 工作区 API 只使用 `X-Collaboration-Session`，不复用项目管理平台 Bearer Token。
- 项目大厅使用服务端 `HttpOnly` Cookie；JavaScript 不读取大厅令牌。
- 模型与引擎地址必须与当前页面同源，界面不展示轻量化名、NAS 或真实模型路径。
- 项目内不提供项目切换器；更换项目必须返回项目大厅或项目管理平台重新进入。
