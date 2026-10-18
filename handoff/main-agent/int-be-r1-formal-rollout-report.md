# INT-BE-R1：统一后端正式发布报告

更新时间：2026-07-17

状态：`正式发布已完成，可回滚`

## 一、发布结论

数据中台与项目协同已经使用同一个由 `main` 构建的正式后端 JAR。旧的 collaboration G1 临时 JAR 不再承载正式 `8080`，但其文件和启动配置已经备份，可在发布异常时恢复。

本次只切换后端运行包，没有替换两套前端静态包，没有推进 Flyway，也没有修改 NAS、MinIO 或 Station 数据。

## 二、正式基线

- 源码提交：`f38a255 feat: unify data hub and collaboration backend`
- 正式 JAR：`/Users/vc/.zhuoyu-delivery/deployments/delivery-app-unified-int-be-r1-f38a255-2d48c331526c.jar`
- SHA-256：`2d48c331526c8786d5d473d7ad207e0e3cc0203410b16e372e06f7324b15f6c7`
- 正式端口：`8080`
- launchd：`com.zhuoyu.datahub.backend`
- 健康检查：`UP`
- Flyway：`V48`

两次独立 clean build 的全部模块 JAR 哈希一致；正式 JAR 与已验收的隔离候选 JAR 哈希完全一致。

## 三、发布前保护

回滚目录：

`/Users/vc/.zhuoyu-delivery/backups/int-be-r1-20260717-105514`

已保存：

- 旧 collaboration G1 JAR。
- 切换前 launchd plist。
- 正式数据库 Schema 备份。
- Flyway 历史备份。
- 数据库关键计数基线。
- 切换前运行命令和 JAR 哈希。
- 统一发布包迁移文件清单。

正式数据库约 11.9 GB，本批没有数据库迁移，因此采用 Schema/Flyway/关键计数基线加旧运行包的回滚组合，没有额外生成一份大体积全库副本。

## 四、正式环境验证

### 数据中台

- 后端健康：`UP`
- 对象优先读取：`PASS=7 FAIL=0`
- file-access：`PASS=18 FAIL=0`
- `datahub.zhuoyusmart.top`：HTTP `200`

### 项目协同

- `collab.zhuoyusmart.top`：HTTP `200`
- 未登录项目列表：拒绝。
- 公司账号登录：通过。
- 503 项目可见并可进入。
- 项目会话锁定 503；尝试访问 504 被拒绝，违规会话随即失效。
- 503 READY 模型 Viewer 会话签发成功。
- `root.glt` 通过协同受控票据 Range 读取返回 `206`，内容非空。
- 旧匿名模型路径不可读取；伪造 Viewer ticket 被拒绝。
- 引擎静态脚本按既有 Viewer 契约可读取，但不包含项目模型数据。
- logout 后原 Viewer 会话立即失效。
- 项目列表和上下文响应未发现 NAS 路径、对象 key、bucket、密码或 secret 泄露。

### 数据库

- Flyway 最新成功版本仍为 `V48`。
- 本次发布没有执行新迁移。
- 关键业务表可正常读取。
- 协同冒烟只产生正常短期会话与审计行为，没有创建 M3Y 治理 batch。

## 五、回滚边界

如果统一后端出现发布级故障，可使用回滚目录中的旧 JAR 和旧 launchd plist 恢复 collaboration G1 运行包。回滚时不需要回退数据库，因为本次没有推进迁移。

不得删除该回滚目录，直到统一后端至少完成一个稳定运行观察周期并由主 agent 单独确认。

## 六、后续共同开发规则

1. `main` 是唯一正式后端来源。
2. 数据中台与项目协同可以继续在独立短分支开发，但不得直接覆盖正式 `8080`。
3. 共享后端改动合并前必须同时回归数据中台与协同安全矩阵。
4. 两套前端继续使用独立域名和独立静态发布目录。
5. Flyway 版本由主 agent 统一分配，功能分支不得各自抢号。
6. 下一条数据主线回到 `M3Y-2B：人工确认软退役`，不因统一后端发布改变既定对象化路线。
