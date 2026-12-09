# 员工登录与项目视点

面板使用 DataHub 的员工会话和项目视点接口。拖入 IFC 后生成的 COS 模型可以直接预览和分享。要在这个模型上保存公司视点，DataHub 还须认可该项目下的具体模型版本。

## 登录与部署

在已经获 DataHub 信任的 HTTPS 域名下挂载面板。例如，在现有 Collab 域名新设 `/viewer-panel/` 前缀时，配置如下。

| 配置项 | 值或来源 |
| --- | --- |
| `VIEWER_PANEL_ORIGIN` | `https://collab.zhuoyusmart.top`，仅协议与域名 |
| `VIEWER_PANEL_PREFIX` | `/viewer-panel` |
| `VIEWER_DATAHUB_URL` | 面板所在 Mac 能访问的真实 DataHub 地址，可用受控本机回环或 HTTPS |
| `VIEWER_DATAHUB_PROJECT_ID` | 管理员指定的真实业务项目 ID。留空时员工仍可转换、分享和预览模型 |

反向代理将此前缀交给面板，并保留原请求路径和浏览器的真实 `Origin`。面板调用 DataHub 的 `password-login`、`auth/me`、`csrf:bootstrap` 和 `logout`；后端负责员工身份、过期时间与 CSRF。面板向浏览器写入自己的 HttpOnly Cookie `viewer_panel_lobby`，路径限定在面板前缀，转发时映射为 DataHub 的大厅会话 Cookie。员工在面板登录一次即可。部署在本机回环地址时，真实登录仍要求 DataHub 已允许该回环 origin。普通公网分享票据仅授权读模型资源。

## 项目与模型绑定

员工从面板打开自己创建的模型时，服务端使用员工会话查询 `GET /api/collaboration/me/projects`。属于已配置项目的员工可以进入现有项目视点流程。随后 Viewer 将精确的模型绑定发送给 `POST /api/collaboration/projects/{projectId}/viewer-records:authorize`。同一个人通过访客分享入口访问时仅获得模型预览权限。

单模型使用随分支封存的 Viewer 核心。它按下表生成视点绑定；分享链接、COS 对象名和面板列表 ID 均不参与计算。

| 字段 | 实际来源 |
| --- | --- |
| `projectId` | 服务器选择并核实的 DataHub 项目 |
| `modelId` | `sample-` 加 `manifest.source.checksum`，即原始 IFC 的 SHA-256 |
| `revisionId` | `snapshot-<IFC SHA-256>-<原始 IFC 字节数>`；末段取 `manifest.source.sizeBytes` |
| `fragmentSha256` | 绑定成功的几何文件摘要，或清单中 `FRAGMENTS_MODEL` 的摘要 |
| `placement` | Viewer 在实际模型上执行 `updateWorldMatrix(true, false)` 后读取的 `matrixWorld.toArray()`，共 16 个数，顺序与 Three.js 一致。这个矩阵记录模型在场景中的摆放位置，相机位置另存于视点 |
| `geometryScale` | 几何单位配置与实际 `model.frag` 字节摘要匹配、状态为 `BOUND` 时取 `metersPerUnit`；其他情况传 `null` |

实现可以在分支内的 [封存 Viewer 源码及制品](vendor/viewer-0.4.0-a970f786a7007ddf.zip) 中核对，相关文件为 `source/src/viewer-sample-source.mjs` 的 `readSampleRequest`、`source/src/main.js` 的 `reviewLiveContext` 及 `source/src/viewer-geometry-units.mjs`。面板传递真实项目与单位证据的适配器见 [panel-viewer.mjs](viewer/panel-viewer.mjs)。

## 新项目模型何时能保存视点

现有 DataHub 先在 `collab_viewer_review_sources` 中按项目和来源键查找启用的模型版本，再逐项匹配几何摘要、摆放矩阵和单位比例。任一项缺失或不符，视点授权返回 404。授权成功后登记该组合的来源关系，之后视点的列表、保存、读取与更新均继续由 DataHub 鉴权。新建分享链接可以复用相同模型；模型保留期和员工视点的项目授权分别生效。

已核对的 DataHub 控制器及当前 Mac 的 8080 运行制品没有对外提供通用来源登记接口。项目成员资格和上传 COS 成功，只证明员工能访问项目和该轻量化包。任意新拖入模型的视点写入，需要 DataHub 维护方按项目补充可信来源准入：从独立受信的转换回执/原模型版本取得原始 IFC、清单和几何文件摘要，从一致的场景与单位证据核对上述模型绑定，再开放该来源。对已准入且精确匹配的来源可沿用现有接口。面板没有写 DataHub 数据表的权限。

此前的独立运维工具 `ViewerReviewExternalAdmission.java` 固定检查福城南项目 844、其 B2 修订锚点和指定四个外部来源的证据摘要，只处理那一次准入。新项目接入由 DataHub 维护方确认合适的项目级准入途径。当前分支的来源匹配验证和转换测试不会为真实项目创建视点。

验收员工视点时，使用实际业务项目的一份已准入、矩阵与比例相符的模型，以公司员工身份在面板打开，保存一个视点、关闭后重新打开、从 DataHub 列表恢复并核对视角。COS 公网文件可下载、模型能渲染或员工登录成功，都应与这个视点验收结果分别记录。
