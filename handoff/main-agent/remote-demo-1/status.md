# REMOTE-DEMO-1 外网模型演示入口状态

更新时间：2026-07-06

## 当前结论

- 外网入口：`https://datahub.zhuoyusmart.top`
- 云服务器：`134.175.238.186`
- 前端：已部署到云服务器 Nginx 静态目录。
- 后端：云服务器通过本机主动建立的 SSH 反向通道访问本机 `8080`。
- 葛兰岱尔静态引擎脚本：已通过同源域名代理。

## 当前通道

Tailscale 已安装到本机，但 macOS Tailscale App 当前报本地服务异常，未成功加入 tailnet。

2026-07-07 复查结论：

- 云服务器 Tailscale 正常，能看到自身 tailnet 节点。
- 本机 Tailscale 网络扩展显示已启用，但 CLI 返回 `Tailscale.CLIError error 1`。
- 本机 GUI 显示空账号状态，执行添加账号时提示 `Unable to add a new user`。
- 本机没有拿到 `100.x` 的 Tailscale 地址。
- 因此故障点在本机 Tailscale App / macOS Network Extension 的本地服务状态，不在平台后端、云服务器 Nginx 或域名解析。

为了不阻塞外出演示，当前启用临时安全通道：

- 本机 LaunchAgent：`com.zhuoyu.datahub.remote-demo-tunnel`
- 本机脚本：`/Users/vc/.zhuoyu-delivery/start-remote-demo-tunnel.sh`
- 云端本机端口：`127.0.0.1:18080`
- 转发目标：本机 `127.0.0.1:8080`

该通道不直接暴露 MySQL、NAS、MinIO 或葛兰岱尔 Station 公网端口。

## 已验证

- `https://datahub.zhuoyusmart.top/` 可访问前端。
- `https://datahub.zhuoyusmart.top/api/visualization-adapter/glandar/static/ThreeJsEngine/glendale.v1.umd.js` 可访问。
- 未登录访问后端用户接口仍返回 401，后端权限边界仍生效。
- 云服务器可通过反向通道访问本机 `/actuator/health`。

## 2026-07-07 登录 403 修复

现象：外网登录页提示 `Request failed with status code 403`。

原因：本机后端 CORS 白名单没有包含 `https://datahub.zhuoyusmart.top`，浏览器登录请求携带该 Origin 后被后端拦截为 `Invalid CORS request`。

处理：已在本机 NAS-MinIO 启动脚本生成的私有配置中追加：

- `delivery.cors.allowed-origins=https://datahub.zhuoyusmart.top`

验证：

- 本机后端带公网 Origin 登录请求返回 200。
- 云服务器 Nginx 反代带公网 Origin 登录请求返回 200。
- 未登录接口仍返回 401，权限边界未放宽。

## 后续建议

1. 继续修复 Tailscale 本机 App 的网络扩展异常，成功后再切回 Tailscale 通道。
2. 用员工账号从外网登录平台，打开 105 项目 READY 模型，确认 Viewer、构件拾取、爆炸、全屏都可用。
3. 确认浏览器 Network 中不再出现 `192.168.1.37:18087` 直连资源。
