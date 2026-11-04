package com.zhuoyu.delivery.datasteward.nas.metadata;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/** Prevents DB-only changes while the real NAS lacks the required safe-update primitive.
 * Creation and ordinary business-file intake are unaffected. No filesystem operation occurs here.
 */
@Component
public final class NasManagedProjectWriteGuard {
    private final NamedParameterJdbcTemplate jdbc;
    public NasManagedProjectWriteGuard(NamedParameterJdbcTemplate jdbc){this.jdbc=jdbc;}

    public boolean manages(long projectId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM data_nas_project_metadata_intents WHERE project_id=:project)",
            Map.of("project",projectId),Boolean.class));
    }
    public void requireDirectProfileWriteAllowed(long projectId) {
        if(manages(projectId))throw new BusinessException("NAS_METADATA_SAFE_UPDATE_UNAVAILABLE",
            "此项目的属性保存在 NAS。当前 NAS 的安全更新方式尚未就绪，本次没有修改属性。",HttpStatus.CONFLICT);
    }
    public void requireExternalWriteAllowed(long projectId) {
        if(manages(projectId))throw new BusinessException("NAS_METADATA_EXTERNAL_SOURCE_BLOCKED",
            "此项目由 NAS 属性文件管理，暂不支持通过 CSV 或飞书覆盖，请在项目属性页查看状态。",HttpStatus.CONFLICT);
    }
    public void requireIdentityUnchanged(long projectId,String proposedName,String proposedManager) {
        if(!manages(projectId))return;
        var rows=jdbc.queryForList("SELECT name,project_manager_name FROM core_projects WHERE id=:project AND deleted=0",Map.of("project",projectId));
        if(rows.size()!=1 || proposedName!=null && !Objects.equals(proposedName,rows.getFirst().get("name"))
            || proposedManager!=null && !Objects.equals(proposedManager,rows.getFirst().get("project_manager_name")))throw identityConflict();
    }
    public void requireClientUnchanged(long projectId,String proposedClient) {
        if(!manages(projectId))return;
        var rows=jdbc.queryForList("SELECT contract_client_name FROM core_project_business_profiles WHERE project_id=:project AND deleted=0",Map.of("project",projectId));
        if(rows.size()!=1 || !Objects.equals(proposedClient,rows.getFirst().get("contract_client_name")))throw identityConflict();
    }
    private static BusinessException identityConflict(){return new BusinessException("NAS_METADATA_IDENTITY_UPDATE_BLOCKED",
        "项目名称、负责人和甲方需与 NAS 属性文件一致。安全更新方式尚未就绪，本次保留原值；财务台账可在这些字段不变时继续维护。",HttpStatus.CONFLICT);}
}
