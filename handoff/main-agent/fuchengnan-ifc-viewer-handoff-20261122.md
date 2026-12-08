# 福城南 IFC 轻量化预览交接

2026 年 11 月 22 日，用户要求暂停本会话的轻量化预览工作，由「制定协同管理平台方案」承接。DataHub 会话回归主平台的项目管理、文件治理和成员权限。交接时保留了线上服务、原模型、已发布成果及任务记录。

「制定协同管理平台方案」已在会话内确认收到交接，将登记已发布成果与待查的 Viewer 问题。

## 正式环境进度

| 环节 | 交接状态 |
| --- | --- |
| 原文件 | 福城南项目 844，文件 145448，第 116068 版，94,990,140 字节。名称为「福城南产业片区11-20-02宗地项目-B2-MEP(20261102).ifc」。使用的是项目中原先上传并已进入对象存储的文件。 |
| 提交与队列 | 管理员从 Collab 文件管理选中原 B2，点击一次「重新轻量化」。原任务 5 留档，任务 6 使用同一文件版本。Mac 同时处理一项，模型菜单已移除 Windows 离线提示，未提交的模型也不会显示为暂停任务。 |
| 转换与回传 | 北京时间 17:37:23 开始，17:58:23 发布，历时 21 分钟。任务 6 成功，成果集 5 的 8 份成果及清单绑定到修订 116068。正式模型菜单显示「可预览」。 |
| 在线预览 | 正式管理员从模型清单双击 B2 能进入 Viewer。首次打开时，10.07 MiB 几何文件的进度停在约 2%，随后页面显示 `network error`。后来也从文件管理双击了同一原文件，进入了该版本的 Viewer。暂停时该次几何下载显示 1%，未观察到渲染和构件点选。正式在线预览仍待验收。 |

## 接手依据

- 正式源站在首次访问期间记录到几何请求 HTTP 200，向下一跳发送了 10,560,478 字节。浏览器却报告网络错误。故障点尚未定位。后续若恢复工作，可从现有原文件直接双击进行复现，沿用成果集 5 即可。
- 同一 B2 的受控浏览器试验已加载 18,752 个构件，并能选中风管段 #229572。普通员工上传、提交、回传和双击在隔离项目另有记录。正式环境本轮使用管理员账号，在线渲染与点选仍以上表为准。
- 已部署的正式后台构建为 `1d66fadb`，Collab 首页文件摘要前八位为 `52167b28`。本轮已批准的短维护结束。交接未发起维护、重新上传、重新转换或修改 NAS 源文件。

[福城南协同文件管理](https://collab.zhuoyusmart.top/p/844/files) · [福城南轻量化模型](https://collab.zhuoyusmart.top/p/844/models)

[正式任务与版本绑定](/Users/vc/.zhuoyu-delivery/candidates/fcn-mac-package-20261122/formal-v116068-state.json) · [正式模型清单](/Users/vc/.zhuoyu-delivery/candidates/fcn-mac-package-20261122/正式06-B2可预览和队列归零.jpg) · [正式预览错误截图](/Users/vc/.zhuoyu-delivery/candidates/fcn-mac-package-20261122/正式07-首轮公网几何流中断.jpg)

[受控环境构件点选](/Users/vc/.zhuoyu-delivery/candidates/fcn-fragments-producer-20261122/native-viewer-ll5qmho9/browser-check.json) · [员工隔离验收](/Users/vc/.zhuoyu-delivery/candidates/fcn-b2-published-viewer-20261122/验收结果.md) · [正式后台切换回执](/Users/vc/.zhuoyu-delivery/releases/fcn-ifc-selected-version-20261122/maintenance/d95f07e23f8841619d8a231584eab75f.json)
