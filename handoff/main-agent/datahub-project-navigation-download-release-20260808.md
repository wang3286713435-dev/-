# DataHub 项目导航与大文件下载正式发布报告

## 结论

- 状态：`RELEASED`
- 产品提交：`c46ad9b52821b13ef9375fdccff8ab86fb1df038`
- 正式 DataHub 静态目录：`/opt/zhuoyu-datahub/releases/formal-c46ad9b5-20260808-000613`
- 正式后端、Flyway、数据库、MinIO 与对象化 Worker 未在本批变更。

## 前端行为

- 项目卡片左键进入文件管理，右键进入项目详情。
- 项目工作区自动收起全局侧栏，返回项目列表自动展开；桌面端左缘 hover/focus 可临时展开。
- 下载改用隐藏 iframe，不再创建或遗留 `about:blank` 页面。
- 桌面 1920/1280 与移动 390 宽度浏览器验收通过，无横向溢出。
- 前端测试 `87/87`、TypeScript 检查和生产构建通过；仅保留既有 Vite chunk warning。

## 静态发布

- dist manifest SHA-256：`d0ecfb8c7e674b6fb24419f1f0e3f1bfec73cc6bed1a252694ea0623f15bbe4a`
- 正式 `index.html` SHA-256：`e7979a1d13c59d2596d6ca9d50a5133c97f2a522adddfed4fc56f5206bff6957`
- DataHub Nginx 配置 SHA-256：`427a99eeabfc2411b40e2efb54d62db254109e6a76886bd581085a56a584699b`
- 回滚入口：`/root/zhuoyu-rollbacks/datahub-static-20260808-000613/rollback.sh`

## 下载链路修复

- 504 根因：`download.zhuoyusmart.top` 原 upstream 指向已失效的远端地址。
- 修复：upstream 切换到受 LaunchAgent 托管的稳定反向隧道 `127.0.0.1:18080`。
- Nginx 未配置 `limit_rate`、`proxy_limit_rate` 或流量整形；保留 300 秒超时、关闭代理缓冲。
- 下载 Nginx 配置 SHA-256：`b4f84f4ab45bc8f3ca39157e86b77a725127127a292c7010ff9c98a3e94a5df9`
- 下载网关回滚入口：`/root/zhuoyu-rollbacks/download-gateway-20260808-000613/rollback.sh`

正式反向隧道已绑定物理网卡，避免 VPN 虚拟路由拖慢：

- LaunchAgent：`com.zhuoyu.datahub.remote-demo-tunnel`
- PID：`82673`
- wrapper SHA-256：`9e010004cc8cd6409b09d8752ce8b5e6dcd93d347e289498c4325a7932653805`
- 回滚入口：`/Users/vc/.zhuoyu-delivery/rollbacks/remote-demo-tunnel-20260808-000613/rollback.sh`
- 临时测试端口 `18081` 已关闭。

## 真实文件验收

抽取一份正式 `OBJECT_STORED` 文件，大小 `60,072,171` 字节，未在报告中记录对象定位：

| 路径 | 结果 | 吞吐 |
| --- | --- | ---: |
| 正式域名 Range 1 MiB | `206`，范围与总长正确 | `8.80 Mbps` |
| 正式域名完整下载 | `200`，字节数与 SHA-256 一致 | `5.58 Mbps` |
| DataHub/MinIO 本机直连 | `200`，字节数与 SHA-256 一致 | `386.83 Mbps` |
| 云端 Nginx 本机 TLS | `200`，完整文件 | `95.91 Mbps` |
| 正式反向隧道直连 | `200`，完整文件 | `86.25 Mbps` |

结论：应用、MinIO、Nginx 和反向隧道都远高于 `10 Mbps`，没有平台限速。当前公网端到端约 `5.58 Mbps`，瓶颈是云服务器公网出口带宽档位；现有配置已把可用公网带宽跑满。若必须保证外网不低于 `10 Mbps`，需要将云主机公网带宽升级到至少 `10 Mbps`，建议预留到 `20 Mbps`。

办公室内网的 DataHub/MinIO 实际能力超过 `300 Mbps`，但当前没有部署 split-horizon DNS，员工访问公网域名仍会绕行云端。后续若要求所有内网员工自动走全速链路，需要单独配置内网 DNS 将下载域名解析到内网入口。

## 正式基线

- 后端 PID：`12774`
- 后端 JAR：`delivery-app-v86-1f0c79c4.jar`
- JAR SHA-256：`4a9028b5db3a5af5754722831a15413c8468c07b123f60d207bc1e84e85d17ed`
- health：`UP`
- Flyway：`V86`，失败迁移 `0`
