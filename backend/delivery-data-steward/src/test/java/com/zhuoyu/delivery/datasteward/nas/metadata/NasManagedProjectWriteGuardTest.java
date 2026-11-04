package com.zhuoyu.delivery.datasteward.nas.metadata;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileUpdateRequest;
import com.zhuoyu.delivery.datasteward.asset.repository.BimAssetRepository;
import com.zhuoyu.delivery.datasteward.project.application.ProjectBusinessProfileApplicationService;
import com.zhuoyu.delivery.datasteward.project.contract.repository.ProjectContractRepository;
import com.zhuoyu.delivery.datasteward.project.contract.repository.ProjectContractRepository.ProfileWrite;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileImportRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileFeishuSyncRequest;
import com.zhuoyu.delivery.datasteward.project.application.ProjectBusinessProfileFeishuSyncApplicationService;
import com.zhuoyu.delivery.datasteward.project.feishu.FeishuBitableClient;
import com.zhuoyu.delivery.datasteward.project.feishu.FeishuBitableProperties;
import java.util.List;
import java.util.Map;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;

class NasManagedProjectWriteGuardTest {
    private JdbcTemplate sql;
    private NamedParameterJdbcTemplate jdbc;
    private NasManagedProjectWriteGuard guard;
    @BeforeEach void setup() {
        var ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        sql=new JdbcTemplate(ds);jdbc=new NamedParameterJdbcTemplate(ds);guard=new NasManagedProjectWriteGuard(jdbc);
        sql.execute("CREATE TABLE data_nas_project_metadata_intents(project_id BIGINT PRIMARY KEY,state VARCHAR(20))");
        sql.execute("CREATE TABLE core_projects(id BIGINT PRIMARY KEY,code VARCHAR(80),name VARCHAR(80),project_manager_name VARCHAR(80),status VARCHAR(20),asset_status VARCHAR(20),deleted INT,updated_by BIGINT)");
        sql.execute("CREATE TABLE core_roles(id BIGINT,code VARCHAR(80),deleted INT)");
        sql.execute("CREATE TABLE core_user_project_roles(user_id BIGINT,project_id BIGINT,role_id BIGINT,deleted INT)");
        sql.execute("""
            CREATE TABLE core_project_business_profiles(project_id BIGINT PRIMARY KEY,contract_client_name VARCHAR(80),
            contract_amount DECIMAL(20,2),received_amount DECIMAL(20,2),source_payment_progress_percent DECIMAL(8,2),
            payment_status VARCHAR(30),expected_payment_date DATE,payment_reminder_lead_days INT,business_remark VARCHAR(200),
            stage_payment_summary_json VARCHAR(2000),profile_source VARCHAR(30),last_sync_direction VARCHAR(30),
            updated_by BIGINT,row_version BIGINT,deleted INT,budget_amount DECIMAL(20,2),project_progress_percent DECIMAL(8,2),currency_code VARCHAR(10))
            """);
        sql.update("INSERT INTO core_projects VALUES(1,'NAS-1','项目一','负责人','ACTIVE','ACTIVE',0,7)");
        sql.update("INSERT INTO data_nas_project_metadata_intents VALUES(1,'PENDING')");
        sql.update("INSERT INTO core_project_business_profiles(project_id,contract_client_name,profile_source,last_sync_direction,row_version,deleted,budget_amount,project_progress_percent,currency_code) VALUES(1,'甲方','NAS_PENDING','MANUAL',1,0,1000,20,'CNY')");
    }
    @Test void pendingAndVerifiedProjectsRejectDbOnlyAndExternalWritesButLegacyProjectsRemainAllowed() {
        blocked(() -> guard.requireDirectProfileWriteAllowed(1),"NAS_METADATA_SAFE_UPDATE_UNAVAILABLE");
        blocked(() -> guard.requireExternalWriteAllowed(1),"NAS_METADATA_EXTERNAL_SOURCE_BLOCKED");
        sql.update("UPDATE data_nas_project_metadata_intents SET state='VERIFIED'");
        blocked(() -> guard.requireDirectProfileWriteAllowed(1),"NAS_METADATA_SAFE_UPDATE_UNAVAILABLE");
        assertThatCode(() -> {guard.requireDirectProfileWriteAllowed(2);guard.requireExternalWriteAllowed(2);}).doesNotThrowAnyException();
    }
    @Test void managedIdentityClientAndMissingProfileCannotBeOverwritten() {
        assertThatCode(() -> {guard.requireIdentityUnchanged(1,"项目一","负责人");guard.requireClientUnchanged(1,"甲方");}).doesNotThrowAnyException();
        blocked(() -> guard.requireIdentityUnchanged(1,"新名称",null),"NAS_METADATA_IDENTITY_UPDATE_BLOCKED");
        blocked(() -> guard.requireIdentityUnchanged(1,null,"新负责人"),"NAS_METADATA_IDENTITY_UPDATE_BLOCKED");
        blocked(() -> guard.requireClientUnchanged(1,null),"NAS_METADATA_IDENTITY_UPDATE_BLOCKED");
        sql.update("DELETE FROM core_project_business_profiles");
        blocked(() -> guard.requireClientUnchanged(1,"甲方"),"NAS_METADATA_IDENTITY_UPDATE_BLOCKED");
    }
    @Test void sharedProfileServiceRejectsBeforeMutationAndPreservesPermissionAndExpectedVersionChecks() throws Exception {
        var roles=mock(SystemRoleApplicationService.class);var audit=mock(AuditLogApplicationService.class);
        var service=new ProjectBusinessProfileApplicationService(jdbc,audit,roles);
        ReflectionTestUtils.setField(service,"nasMetadataGuard",guard);
        var mapper=new ObjectMapper();
        var request=mapper.readValue("{\"expectedVersion\":1,\"budgetAmount\":2000}",ProjectBusinessProfileUpdateRequest.class);
        blocked(() -> service.updateBusinessProfile(7L,1L,request),"PROJECT_BUSINESS_PROFILE_EDIT_FORBIDDEN");
        when(roles.isSuperAdmin(7L)).thenReturn(true);
        var missing=mapper.readValue("{\"budgetAmount\":2000}",ProjectBusinessProfileUpdateRequest.class);
        blocked(() -> service.updateBusinessProfile(7L,1L,missing),"PROJECT_BUSINESS_PROFILE_EXPECTED_VERSION_REQUIRED");
        blocked(() -> service.updateBusinessProfile(7L,1L,request),"NAS_METADATA_SAFE_UPDATE_UNAVAILABLE");
        assertThat(sql.queryForObject("SELECT budget_amount FROM core_project_business_profiles",BigDecimal.class)).isEqualByComparingTo("1000");
        verifyNoInteractions(audit);
    }
    @Test void contractFinancialUpdatePreservesNasAttributesSourceAndOptimisticLock() {
        var repository=new ProjectContractRepository(jdbc);ReflectionTestUtils.setField(repository,"nasMetadataGuard",guard);
        var write=new ProfileWrite(1L,"甲方",new BigDecimal("5000"),new BigDecimal("2000"),new BigDecimal("40"),"PARTIAL",null,7,"财务记录","[]",7L);
        assertThat(repository.updateProfile(write,1)).isEqualTo(1);
        assertThat(repository.updateProfile(write,1)).isZero();
        var row=sql.queryForMap("SELECT * FROM core_project_business_profiles");
        assertThat((BigDecimal)row.get("budget_amount")).isEqualByComparingTo("1000");
        assertThat((BigDecimal)row.get("project_progress_percent")).isEqualByComparingTo("20");
        assertThat(row).containsEntry("profile_source","NAS_PENDING").containsEntry("last_sync_direction","MANUAL").containsEntry("row_version",2L);
        var changed=new ProfileWrite(1L,"外来甲方",write.contractAmount(),write.receivedAmount(),write.paymentProgressPercent(),write.paymentStatus(),null,7,"","[]",7L);
        blocked(() -> repository.updateProfile(changed,2),"NAS_METADATA_IDENTITY_UPDATE_BLOCKED");
        blocked(() -> repository.updateProjectName(1L,"外来名称",7L),"NAS_METADATA_IDENTITY_UPDATE_BLOCKED");
        blocked(() -> repository.createProfile(write),"NAS_METADATA_EXTERNAL_SOURCE_BLOCKED");
        assertThat(sql.queryForObject("SELECT row_version FROM core_project_business_profiles",Long.class)).isEqualTo(2L);
    }
    @Test void bulkProjectUpsertCannotRenameManagedProject() {
        var repository=new BimAssetRepository(jdbc);ReflectionTestUtils.setField(repository,"nasMetadataGuard",guard);
        blocked(() -> repository.upsertProject("NAS-1","新名称",null,null,null,null,null,7L),"NAS_METADATA_IDENTITY_UPDATE_BLOCKED");
        assertThat(sql.queryForObject("SELECT name FROM core_projects",String.class)).isEqualTo("项目一");
    }
    @Test void csvAndFeishuInboundCannotApplyAndFeishuOutboundNeverCallsRemoteUpdate() {
        for (String column : List.of("planned_start_date DATE", "planned_delivery_date DATE", "actual_delivery_date DATE", "feishu_record_id VARCHAR(80)", "feishu_last_modified_at TIMESTAMP", "last_synced_at TIMESTAMP")) {
            sql.execute("ALTER TABLE core_project_business_profiles ADD " + column);
        }
        sql.execute("CREATE TABLE core_project_feishu_sync_bindings(project_id BIGINT,feishu_record_id VARCHAR(80),sync_status VARCHAR(40),deleted INT,feishu_app_token VARCHAR(80),feishu_table_id VARCHAR(80),last_error VARCHAR(1000),updated_by BIGINT)");
        sql.execute("CREATE TABLE core_project_feishu_sync_events(project_id BIGINT,event_type VARCHAR(80),sync_direction VARCHAR(80),sync_status VARCHAR(80),source_name VARCHAR(80),feishu_record_id VARCHAR(80),matched_by VARCHAR(80),changed_fields_json VARCHAR(2000),error_code VARCHAR(80),error_message VARCHAR(1000),created_by BIGINT)");
        sql.update("INSERT INTO core_project_feishu_sync_bindings VALUES(1,'record-1','BOUND',0,'app','table',NULL,7)");
        var roles=mock(SystemRoleApplicationService.class);when(roles.isSuperAdmin(7L)).thenReturn(true);
        var audit=mock(AuditLogApplicationService.class);
        var profiles=new ProjectBusinessProfileApplicationService(jdbc,audit,roles);
        ReflectionTestUtils.setField(profiles,"nasMetadataGuard",guard);
        var csv=new ProjectBusinessProfileImportRequest("TEST","项目编号,项目名称,预算\nNAS-1,项目一,2000",true);
        blocked(() -> profiles.applyBusinessProfileImport(7L,csv),"NAS_METADATA_EXTERNAL_SOURCE_BLOCKED");
        var properties=mock(FeishuBitableProperties.class);when(properties.configured()).thenReturn(true);
        when(properties.getAppToken()).thenReturn("app");when(properties.getTableId()).thenReturn("table");
        var remote=mock(FeishuBitableClient.class);
        when(remote.readRecords(anyInt())).thenReturn(new FeishuBitableClient.FeishuBitableReadResult(
            List.of(new FeishuBitableClient.FeishuBitableRecord("record-1",Map.of("项目编号","NAS-1","项目名称","外部名称","合同甲方","外部甲方"))),1));
        var service=new ProjectBusinessProfileFeishuSyncApplicationService(jdbc,properties,remote,profiles,roles);
        ReflectionTestUtils.setField(service,"nasMetadataGuard",guard);
        var request=new ProjectBusinessProfileFeishuSyncRequest(10,true);
        blocked(() -> service.apply(7L,request),"NAS_METADATA_EXTERNAL_SOURCE_BLOCKED");
        var result=service.pushBoundWriteback(7L,request);
        assertThat(result.failedCount()).isEqualTo(1);assertThat(result.appliedCount()).isZero();
        verify(remote,never()).updateRecord(anyString(),anyMap());
        assertThat(sql.queryForObject("SELECT error_code FROM core_project_feishu_sync_events",String.class)).isEqualTo("NAS_METADATA_EXTERNAL_SOURCE_BLOCKED");
        assertThat(sql.queryForObject("SELECT profile_source FROM core_project_business_profiles",String.class)).isEqualTo("NAS_PENDING");
        assertThat(sql.queryForObject("SELECT budget_amount FROM core_project_business_profiles",BigDecimal.class)).isEqualByComparingTo("1000");
        verifyNoInteractions(audit);
    }
    private static void blocked(Runnable action,String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(BusinessException.class,exception -> assertThat(exception.getCode()).isEqualTo(code));
    }
}
