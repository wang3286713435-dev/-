# DataHub 文件维护正常管理入口候选

基线 c3cf360ca085e4685ab8e8bb90c639fb3e053694（e210 前端制品源码），独立分支 codex/datahub-maintenance-entry-20261104。仅修改 DataHub frontend、针对性测试、设计/交接文档；未改 backend/Collab/Viewer/runtime，也未部署。

对象存储页顶层“高级管理”入口仅 SUPER_ADMIN 可见，打开独立文件维护面板。入口和面板不依赖 summary 成功、hasSnapshot 或任何项目存在；真实页面模板 AST 测试验证此边界，因此 QUIESCENT 阶段其他文件 API 暂停时仍可进入恢复面板。原 Autopilot 开始/暂停/继续命令完全保留。

GET 状态展示业务状态/activeWork；暂停与恢复都先弹确认，之后重新 GET，绑定新 runId/buildSha256/work.rowVersion 发一次 POST。CAS/403/404/超时/审计错误后仅刷新状态，禁自动重放。使用现有 http/session 拦截器和已有 _skipAuthRefresh 选项，没有自造/提取 token、临时凭据工具或后端绕过。组件关闭、失权或管理员身份变更后不会延续确认并发送 mutation；身份不同会新建面板实例。技术标识不呈现在界面。

冻结 e210 Controller/Service/Gate 核验：仅 OPEN 可 drain，QUIESCENT且activeWork0才可resume；RECOVERY_REQUIRED 的 drain 不转换状态，故仅提示维护人员核查且禁动作；不重写 gate/state。旧后端404显示当前版本暂不支持、禁用操作。

验证：新增15项（真实SFC编译执行、页面AST、API不重放/错误/shape、状态机新鲜参数/取消/身份/恢复条件等），完整 pnpm test 270/270，fail0/skip0；vue-tsc -p tsconfig.file-maintenance.json 修改依赖图（含真实页面与新增组件/测试）0诊断。pnpm run build 通过，Vite 仍有既有大chunk警告。根tsconfig files=[]，构建内的默认vue-tsc不能代表全app类型通过；显式 -p tsconfig.app.json 仍有166个既有诊断，与最初旧文件诊断集合完全相同，无新增文件/对象存储页诊断。测试使用独立 tests/file-maintenance + Node测试图，避免把Node全局类型引入app从而改变旧timer类型。

依赖独立 offline frozen lock copy 安装，233复用/0下载，未写C node_modules。现有 pnpm-lock.yaml 未变。候选完整 dist、源码/逐文件SHA、归档解包校验和日志在 /Users/vc/.zhuoyu-delivery/releases/nas-manager-e210-release-preparation-20261104/datahub-maintenance-candidate。

本轮没有浏览器实际点击/线上验收、后端服务调用或发布；管理员真实会话和正式维护操作由root按切换协议使用，不再次要求用户登录。root计划quiet保持QUIESCENT完成核验后停止，再active共享状态目录启动QUIESCENT，最后通过该正常UI一次resume。真实运行/双端读取/用户体验验收单列。部署仍须保留现网旧静态资产，不能仅用候选整包清空正式根。
