# 投影目录统一文件写入规则实施计划

日期：2026-08-10

规格：`docs/superpowers/specs/2026-08-10-projected-directory-unified-write-policy-design.md`

## 执行顺序

1. **CONTRACT-RED**：增加迁移与服务测试，证明投影目录创建、统一权限和前端能力判断当前失败。
2. **PERMISSION-GREEN**：追加下一个空闲 Flyway，补齐统一文件命令权限及 `DATA_STEWARD_FILE_MANAGE` 继承。
3. **DIRECTORY-GREEN**：写状态与目录命令改用 `AuthorizationGateway`；投影目录下只创建 MySQL 逻辑子目录。
4. **FRONTEND-GREEN**：上传、文件夹上传、新建目录和拖拽统一消费服务端能力，删除角色和目录类型硬编码。
5. **REGRESSION**：运行 data-steward 聚焦测试、前端测试与生产构建、后端 clean package 和迁移契约。
6. **ISOLATED-18184**：在 fresh 隔离库与一次性 MinIO/ClamAV 验证正反权限、投影目录、逻辑子目录、上传、Range、撤权和 NAS 零修改。
7. **DELIVERY**：只提交规格、迁移、后端、前端和验收脚本的窄改动；正式 8080 与正式数据库等待独立发布批准。
