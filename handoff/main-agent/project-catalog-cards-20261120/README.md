# DataHub 项目管理首页

正式入口为 [项目管理](https://datahub.zhuoyusmart.top/data-steward/catalog)。桌面并排显示两张项目卡片，窄屏自动显示一张。项目名称和「项目总览」进入对应项目，「进入协同」沿用当前账号已有的项目授权。

[源码补丁](project-catalog.patch) 包含界面、建筑纹理、读取逻辑和回归测试。补丁基准为 2026-11-20 已上线的文件治理详情版，应用目录为该版本源码的 `frontend/`。在匹配基准上先用 `git apply --check` 核对。正式前端源码在 [datahub/frontend](/Users/vc/.zhuoyu-delivery/candidates/project-catalog-cards-20261120/datahub/frontend)。

| 版本 | SHA-256 |
| --- | --- |
| 上一版入口 | `6b3a17944e0d215d12e600ea17442d163471af67a703ba47e48179764acc9404` |
| 本版入口 | `31e3007e8efda3e132c6e994c5530f672b2e7d73e410f4709b2a1c0221a4ae1f` |
| 源码补丁 | `980fd9a5558ce8819fcf1cec8d6125e4c34017d73820e3dc570ecc9211d0fbe1` |

文件入库使用当前文件版本的批量统计，待治理文件与项目详情采用相同的质量清单。临时项目的文件统计位于其协同工作区。业务进度未填写时保留空值。

341 项前端测试与类型检查通过。隔离浏览器核验了 1600、1280、390 像素宽度的管理员视图和 1080 像素的员工视图。正式站核验了项目列表、搜索、项目总览、新增项目入口和进入协同。[公网回读](/Users/vc/.zhuoyu-delivery/acceptance/project-catalog-cards-20261120/public-after.json) · [浏览器实测](/Users/vc/.zhuoyu-delivery/acceptance/project-catalog-cards-20261120/official-ui.json) · [正式画面](/Users/vc/.zhuoyu-delivery/acceptance/project-catalog-cards-20261120/正式项目管理首页-页面.jpg) · [单站切换与回退](/Users/vc/.zhuoyu-delivery/candidates/project-catalog-cards-20261120/静态发布.md)
