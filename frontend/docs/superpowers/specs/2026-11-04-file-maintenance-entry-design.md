# 文件维护管理员入口（已批准边界）

在对象存储页增加仅 SUPER_ADMIN 可见的“高级管理”入口，打开独立文件维护面板。沿用既有 Element Plus 抽屉/确认对话框和正常 http 认证客户端；不混用 Autopilot 暂停，不提供临时 fetch/token 工具。root 已完成需求/备选方案审阅；本文件落实已批准设计，不新增产品功能。

面板实时 GET /api/data-steward/file-maintenance，显示业务状态、尚在处理任务数及刷新按钮，不显示 runId/buildSha256/rowVersion 等技术身份。OPEN 可暂停；暂停前明确“暂停新的文件访问和后台任务，等待已开始工作结束，已有数据不会删除”。QUIESCENT 且 activeWork=0 可恢复。DRAINING 提示等待并手动刷新。RECOVERY_REQUIRED 在冻结 e210 FileWorkGate.drain 中不会改变状态，resume 也不允许，因此仅提示运维核查、禁用动作。旧后端404提示当前版本暂不支持。

mutation 每次经确认后重新 GET，重新核权限/状态，用这一响应中的 runId/buildSha256/work.rowVersion 发唯一 POST :drain/:resume。界面忙时禁重复操作；不复用缓存身份，不自动重放 mutation。正常 http 客户端已有 _skipAuthRefresh 选项，用于本API避免401自动重放并保留原HTTP错误状态。冲突/403/网络或审计错误后仅刷新 GET 并给用户明确提示；失败不冒称成功。卸载/身份变化后忽略晚到响应，禁止确认后角色变化仍发POST。

实现分为小 API 类型/解析边界、独立面板状态服务和单独SFC；对象存储页只增加入口与组件挂载。测试实际API协议/不重试、确认和新鲜参数、CAS冲突/旧版404/无权限/恢复条件，以及编译执行SFC权限和按钮接线。跑现有前端测试、修改依赖图类型检查及正式构建；全app历史类型诊断独立记录，不把空root typecheck称为全量通过。源码和完整dist作为独立候选归档，不发布。
