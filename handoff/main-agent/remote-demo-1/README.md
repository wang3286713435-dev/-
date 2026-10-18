# REMOTE-DEMO-1 外网模型演示网关

## 当前结论

本批准备把 `https://datahub.zhuoyusmart.top` 作为外出员工演示入口。云服务器只做 HTTPS 网关和前端静态托管；真实后端、MySQL、NAS MinIO、葛兰岱尔 Station 仍留在公司内网。

## 部署包

生成部署包：

```bash
bash scripts/deploy/remote-demo/build-remote-demo-bundle.sh
```

输出：

```text
tmp/remote-demo-1/zhuoyu-datahub-remote-demo.tar.gz
```

云服务器解压后：

```bash
cp remote-demo.env.example remote-demo.env
vi remote-demo.env
bash install-cloud-nginx-gateway.sh
```

补充说明：仓库同时保留 Caddy 版脚本，但当前 `134.175.238.186` 已有 Nginx 和多个站点，正式建议使用 Nginx 版脚本，避免占用已有 `80/443` 配置。

## 需要人工提供的信息

- 云服务器公网 IP。
- 云服务器 SSH 登录方式。
- `datahub.zhuoyusmart.top` DNS A 记录管理权限。
- 本地平台机器的 Tailscale IP 或 MagicDNS 名称。

## 安全边界

- 不开放 MySQL `3306` 到公网。
- 不开放后端裸 `8080` 到公网。
- 不开放葛兰岱尔 `18086 / 18087` 到公网。
- 不开放 NAS / MinIO 裸端口到公网。
- 外网 Viewer 资源必须走同源路径：
  - `/api/visualization-adapter/glandar/static/ThreeJsEngine/...`
  - `/Tools/output/model/...`

## 验收

```bash
bash check-remote-demo.sh https://datahub.zhuoyusmart.top
```

浏览器验收：

- 员工可登录。
- 105 项目 BIM 协同可打开 READY 模型。
- Network 中不出现 `192.168.1.37:18087`。
- Viewer 非黑屏，可旋转、缩放、拾取、爆炸、全屏。
