# delivery-collaboration（Web V1 安全底座）

这个模块承载 Web V1 的登录、项目大厅、固定项目会话、成员角色、外部邀请、审计和 BIM 安全代理底座。计划、设计、公文、现场和交付等完整业务模块仍按任务图后续实现。

## 安全链路

1. 数据中台用 JWT 签发 2 分钟的一次性跳转票据。
2. 协同端兑换后得到 30 分钟的、只锁定一个项目的工作区会话。
3. Viewer 再签发最长 10 分钟的 Path 级 HttpOnly Cookie；公开 handle 单独不能读模型。
4. 每次上下文请求和每个 Viewer 分片请求都会重新检查用户启用状态、项目成员关系、项目归属和模型 READY 状态。
5. 跳转票据、工作区会话和 Viewer Cookie 在服务端只存 SHA-256 哈希，不存明文。

## 当前边界

- V48 已将 launch、lobby、workspace 和协同 Viewer 会话持久化，数据库只保存哈希。仅已延期的企业微信 OAuth state 使用有上限的单机内存存储。
- 数据中台旧的两条模型路径已取消匿名访问，必须校验 JWT、当前项目和 READY Job；Viewer 改用 15 分钟随机 capability，每个资源请求都重查账号、项目权限和模型绑定。
- Station 返回的模型地址视为不可信输入，只采用任务状态；真实资源地址统一由已配置的 `GLANDAR_STATION_API_BASE` 生成，避免访问任意内网地址。
- 数据中台 Viewer capability 当前为单实例内存会话，重启即安全失效；部署多个后端实例前必须替换为共享票据存储。
- 资产代理会先从 GLANDAR 读取完整文件，再向浏览器返回 Range；大模型高并发前需改为流式转发。
- 企业微信入口保持隐藏，小程序不在当前 Web 批次。

## 配置

```properties
delivery.collaboration.public-base-url=https://collab.zhuoyusmart.top
delivery.collaboration.viewer-cookie-secure=true
```
