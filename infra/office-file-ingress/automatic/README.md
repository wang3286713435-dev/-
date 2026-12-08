# 办公室文件域网关

员工仍从 DataHub 或 Collab 的正式页面打开文件。平台先按原有项目权限签发短时票据。浏览器能够访问办公室文件域时，通过该域读取对应文件的字节。网关只运行 Nginx，不托管项目页面、数据库或 Worker。

## 域名和接入

| 请求 | 允许的浏览器来源 | 处理方式 |
| --- | --- | --- |
| GET `/.well-known/datahub-file-route` | 两个正式站点，命令行也可不附 Origin | 返回 204 和 `X-Zhuoyu-File-Route: office-v1`；没有文件内容 |
| GET `/api/collaboration/asset-content/{handle}` | `https://collab.zhuoyusmart.top` | 正式应用验证已有对象内容票据 |
| GET `/api/collaboration/office-file-content/{handle}` | `https://collab.zhuoyusmart.top` | 正式应用验证办公室文件票据 |
| GET `/api/data-steward/assets/file-access/{ticket}` | `https://datahub.zhuoyusmart.top` | 正式应用验证 DataHub 文件票据 |

员工浏览器用 `credentials: "omit"` 的跨域读取，保留原站的 `Origin`。网关拒绝携带 Cookie、Authorization 或协同登录头的请求，不签发票据，也没有 NAS 路径或公开存储地址。除探测和 CORS 预检外，仅表内三条文件 GET 可转到办公室同机的正式 8080。过期、未授权和无权限响应作为原始 4xx 返回；浏览器可读取状态，前端不应据此重试公网。没有办公网络时，在发起内容请求前由正式前端选用原有外网方式。

企业 DNS 或正式域名系统应将 `files-lan.zhuoyusmart.top` 解析到办公室服务地址。正式网关需要员工浏览器信任且覆盖该名字的证书。仅对受控服务目录挂载 `fullchain.pem` 和 `privkey.pem`，为证书安排正常续期。测试签发的证书和合成的文件票据只在隔离测试期间存在。

## 启用与回退

在证书、当前的正式前端签发逻辑、8080 的对应读取路径均就绪后，使用该目录的 Compose 配置。默认仅绑定办公室 Mac 的 `192.168.1.53:443`；发布前核对该端口实际归属，保留其他受保护服务。如需先做回环验证，设置 `OFFICE_LISTEN_IP=127.0.0.1` 和一个空闲 `OFFICE_HTTPS_PORT`。

```sh
export OFFICE_TLS_DIR=/absolute/path/to/restricted/files-lan-tls
docker compose config --quiet
docker compose up -d --pull never gateway
```

在办公室运行下列探测，确认系统 DNS、证书信任和正式回执。输出应为 204，允许读取的来源和文件路由标记应各只有一个。

```sh
curl --noproxy '*' -sS -D - -o /dev/null \
  -H 'Origin: https://collab.zhuoyusmart.top' \
  https://files-lan.zhuoyusmart.top/.well-known/datahub-file-route
```

正式验收需要在正常员工浏览器读取已加入项目中的文件，以两处下载的文件指纹、实际连接地址及服务器返回的状态为依据。Chrome 的本地网络访问许可、办公室代理或浏览器自带 DNS 会影响个别设备。先在办公网及移动网络各验证一次。单独停止本网关即可让新一轮探测回到原站；已经开始的传输应在停机前完成。

## 隔离回归

```sh
python3 tests/verify.py --receipt /tmp/office-file-auto.json
```

测试使用本机既有 Docker 镜像、curl、OpenSSL 和 Chrome。Linux 可用 `CHROME_BIN` 指向本机 Chrome。所有使用的名称都通过独立浏览器进程的临时解析映射到回环 fixture。真实 Chrome 会分别验证两个正式站点、未授权站点、断开的办公链路和跨域响应头。128 MiB 内容生成后比较 SHA-256，未使用 NAS 员工文件，试验不会安装信任证书。


### 中文预览与原生下载联合验收

传给正式页面的文件响应保留上游内容安全策略，并追加同源嵌入限制。跨域探测页面保持禁止嵌入。浏览器可读取文件策略、Content-Encoding 及分段传输头。网关显式向应用请求 identity 编码。

将真实前端构建中的文件转发脚本交给同一套回归，脚本装载在隔离站点，并锁定 SHA-256。该用例验证原生中文 PDF 预览、内嵌图片、主动内容作为下载处理，以及浏览器解码 gzip 后的长度。

```sh
python3 tests/verify.py --service-worker /path/to/frontend/dist/office-file-route-worker.js --receipt /tmp/office-file-with-worker.json
```

Playwright 模块可通过环境变量 `PLAYWRIGHT_MODULE` 指定。Chrome 仅在临时合成站点使用本次生成的公钥指纹，不修改操作系统证书信任。
