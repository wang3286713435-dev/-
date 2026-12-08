# 公司内网文件入口

员工继续使用现有 DataHub 和项目协同 HTTPS 地址。办公室的内网 DNS 将两个名字指向文件网关，其他网络保持原解析。网关只把受控文件操作送到办公室原应用校验权限。登录、其他业务 API、旧静态资源和原 Viewer 路径继续交给原站。

## 文件路径

| 操作 | 内网接收方 |
| --- | --- |
| Collab 当前或指定版本的预览、下载票据，单文件内容 | 正式应用 8080 |
| Collab 多文件 ZIP 下载票据、ZIP 内容 | 正式应用 8080 |
| Collab 尚未对象化文件的 NAS 只读预览、下载 | 只读服务 18187 |
| DataHub 标准文件票据、文件字节、预览产物清单及准备操作 | 正式应用 8080 |
| 原页面已打开并尝试旧云加速 | 显示刷新提示，刷新后按内网路径继续 |

范围限定为员工在两个正式站点使用的项目文件管理。公开分享、独立模型 Viewer、第三方站点按原设置运行。文件内容仅经对应服务返回；NAS 源文件和 MinIO 桶不对浏览器开放。网关直接传递 HTTP Range 和后端的 200、206 或 416 响应。未对象化文件的 NAS 处理器可能只支持完整响应。Office 转换允许最长连续 420 秒没有上游响应数据。

两个应用通过**内网客户端构建**加载。仅在应用 HTML 的 head 插入 `<meta name="zhuoyu-file-transport" content="office-lan">`。同一地址的原网页、已存书签、旧版模块、公网登录与项目权限仍由原系统处理。已从外网打开的标签应刷新一次。网关拒绝将收到的旧云缓存决策送往公网。已经签发且浏览器直接打开的第三方链接有独立的有效期，无法由同域网关改写。

## 部署输入

1. 准备一个员工浏览器信任的服务证书，证书须同时包含 `datahub.zhuoyusmart.top` 和 `collab.zhuoyusmart.top`。将完整证书链及配套私钥分别放在网关受限目录的 `fullchain.pem`、`privkey.pem`。测试脚本签发的一次性证书仅用于隔离回归。生产证书须有续期负责人，续期换证后运行 `docker compose exec ingress nginx -t` 并平滑 reload。
2. 将同一版 DataHub、Collab **内网客户端**的构建目录分别指定给 Compose，只挂载 `dist`。这两个目录应只包含可发布静态文件。容器须能通过 `host.docker.internal` 访问办公室宿主机的 8080 和 18187。
3. 办公网接口绑定本轮实测为 `192.168.1.53`。准备固定地址或 DHCP 保留，检查 443 无占用，入口仅在办公子网开放，路由器不对互联网作端口映射。将下列变量按现场填写，可以先执行配置校验，无需启动服务。

```sh
export OFFICE_LISTEN_IP=192.168.1.53
export OFFICE_TLS_DIR=/absolute/path/to/private/tls
export OFFICE_DATAHUB_DIST=/absolute/path/to/office-build/datahub/frontend/dist
export OFFICE_COLLAB_DIST=/absolute/path/to/office-build/collab/collaboration-frontend/dist
docker compose config --quiet
```

4. 在获准的试用窗口运行 `docker compose up -d --pull never ingress`。先在受控员工设备用单机临时解析验证两个 HTTPS 站点；curl 可用 `--noproxy '*'` 和 `--resolve` 保留正式域名和证书验证。检查真实权限、文件指纹、Office 页面和实际连接地址后，再对办公室启用两条内部 A 记录。办公 IPv6 未部署时应检查这两个域的内部 AAAA 查询为空，避免客户端优先选择公开 IPv6。启用独立加密 DNS、VPN 或系统代理的设备，需从浏览器实测实际连接的目的地址。
5. 目前配置从独立的公有 DNS 解析普通业务上游，以同域 HTTPS 校验公有 CA，将登录等请求送至原站；内网 DNS 回环会被拒绝。公司已有固定的独立递归解析服务时，可在 `nginx/upstreams.conf` 配置该服务。不要让这个上游解析器将同一主机名指回办公网关。

## 验收与回退

从办公室以已有员工身份打开已加入的项目。对同一份有权文件比较下载指纹、长度和响应地址，打开中文 Office 预览；检查无权项目继续拒绝。对象支持 Range 时核对 206 和 Content-Range；NAS 未提供 Range 时保留真实结果。分别从办公网和外网验收，不将本机容器互传速度当成员工实际带宽。

回退时先恢复两个域名的办公室 DNS 配置，确认员工设备已重新解析并回到原站，再移除此套网关。保留两平台原本的公网部署。网关没有业务数据库、存储卷、Worker 或可写 NAS 挂载。

回归使用 Docker 中已存在的固定 Nginx 镜像和 `python:3.12-slim`。下述命令在无公网出口的临时网络启动两个一次性容器，并在完成或失败时清理对应资源。

```sh
python3 tests/verify.py --receipt /tmp/office-file-verification.json
```
