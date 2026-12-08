package com.zhuoyu.delivery.collaboration.membership.application;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;
import com.zhuoyu.delivery.collaboration.membership.domain.*;
import com.zhuoyu.delivery.collaboration.membership.repository.JdbcProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.project.gateway.JdbcCoreProjectMembershipSource;
import com.zhuoyu.delivery.core.auth.application.*;
import com.zhuoyu.delivery.core.rbac.application.ProjectAuthorizationApplicationService;
import com.zhuoyu.delivery.core.rbac.repository.PermissionRepository;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.systemrole.repository.SystemRoleRepository;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;

/** Isolated H2 SQL + real shared authorization and collaboration projection; no external services. */
class SimpleProjectPermissionsIntegrationTest {
    JdbcTemplate jdbc;
    ProjectAuthorizationApplicationService authorization;
    SystemRoleApplicationService systemRoles;
    JdbcCoreProjectMembershipSource memberships;
    JdbcProjectRoleRepository roles;
    @BeforeEach void setup() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(ds);
        for (String sql : List.of(
            "CREATE TABLE core_users(id BIGINT PRIMARY KEY,status VARCHAR(16),account_type VARCHAR(32),deleted INT,auth_version BIGINT)",
            "CREATE TABLE core_projects(id BIGINT PRIMARY KEY,status VARCHAR(16),asset_status VARCHAR(16),deleted INT)",
            "CREATE TABLE core_roles(id BIGINT PRIMARY KEY,code VARCHAR(64),template_status VARCHAR(16),deleted INT)",
            "CREATE TABLE core_user_project_roles(id BIGINT PRIMARY KEY,user_id BIGINT,project_id BIGINT,role_id BIGINT,deleted INT)",
            "CREATE TABLE core_system_roles(id BIGINT PRIMARY KEY,code VARCHAR(64),deleted INT)",
            "CREATE TABLE core_user_system_roles(id BIGINT PRIMARY KEY,user_id BIGINT,system_role_id BIGINT,deleted INT)",
            "CREATE TABLE core_permissions(id BIGINT PRIMARY KEY,code VARCHAR(128),name VARCHAR(128),deleted INT)",
            "CREATE TABLE core_user_project_denials(user_id BIGINT,project_id BIGINT,deleted INT)",
            "CREATE TABLE core_user_permission_denials(user_id BIGINT,project_id BIGINT,permission_id BIGINT,deleted INT)",
            "CREATE TABLE collab_project_members(id BIGINT PRIMARY KEY,project_id BIGINT,user_id BIGINT,status VARCHAR(16),member_type VARCHAR(16))"
        )) jdbc.execute(sql);
        jdbc.update("INSERT INTO core_users VALUES(7,'ACTIVE','COMPANY',0,1),(8,'ACTIVE','COMPANY',0,1),(9,'ACTIVE','COMPANY',0,1),(10,'ACTIVE','COLLAB_EXTERNAL',0,1)");
        jdbc.update("INSERT INTO core_projects VALUES(503,'ACTIVE','ACTIVE',0),(504,'ACTIVE','ACTIVE',0)");
        jdbc.update("INSERT INTO core_roles VALUES(1,'PROJECT_OWNER','ACTIVE',0)");
        jdbc.update("INSERT INTO core_user_project_roles VALUES(1,8,503,1,0),(2,10,503,1,0)");
        jdbc.update("INSERT INTO core_system_roles VALUES(1,'SUPER_ADMIN',0),(2,'COMPANY_MANAGEMENT',0)");
        jdbc.update("INSERT INTO core_user_system_roles VALUES(1,7,1,0),(2,9,2,0)");
        int id=0;
        for(String code:List.of("CORE_PROJECT_SWITCH","CORE_PROJECT_ROLE_MANAGE","TEAM:MANAGE:PROJECT","FILE:VIEW:PROJECT","FILE:DOWNLOAD:PROJECT","FILE:UPLOAD","FILE:RENAME","DATA_STEWARD_FILE_PREVIEW","DATA_STEWARD_FILE_DOWNLOAD"))
            jdbc.update("INSERT INTO core_permissions VALUES(?,?,?,0)", ++id, code,code);
        jdbc.update("INSERT INTO collab_project_members VALUES(17,503,7,'ACTIVE','INTERNAL'),(18,503,8,'ACTIVE','INTERNAL'),(19,503,9,'ACTIVE','INTERNAL'),(20,503,10,'ACTIVE','EXTERNAL')");
        var named=new NamedParameterJdbcTemplate(ds);
        var systemRepo=new SystemRoleRepository(named);
        systemRoles=new SystemRoleApplicationService(systemRepo,mock(UnifiedSessionRevocationService.class),mock(AuthorizationMutationLockService.class));
        ReflectionTestUtils.setField(systemRoles,"simpleProjectMembership",true);
        authorization=new ProjectAuthorizationApplicationService(new PermissionRepository(named),systemRoles,true);
        memberships=new JdbcCoreProjectMembershipSource(named);
        memberships.setSharedAuthorization(authorization,systemRepo);
        roles=new JdbcProjectRoleRepository(named);
        roles.setSimplePermissions(new SimpleProjectPermissions(authorization));
    }
    @Test void sharedMembershipControlsBothPlatformsAndRemovalRevokesStaleCollabRows() {
        assertThat(authorization.isAllowed(8L,503L,"FILE:UPLOAD","PROJECT")).isTrue();
        assertThat(roles.findEffectivePermissions(503L,18L)).contains(new ProjectPermission("FILE","UPLOAD",DataScope.PROJECT));
        assertThat(memberships.findActiveProjectMemberRoles(503L,8L)).containsExactly("PARTICIPANT");
        assertThat(memberships.isActiveProjectAdmin(503L,8L)).isFalse();
        assertThat(roles.findEffectivePermissions(504L,18L)).isEmpty();
        assertThat(authorization.isAllowed(8L,504L,"FILE:UPLOAD","PROJECT")).isFalse();
        jdbc.update("UPDATE core_user_project_roles SET deleted=1 WHERE user_id=8");
        assertThat(roles.findEffectivePermissions(503L,18L)).isEmpty();
        assertThat(memberships.findActiveProjectMemberRoles(503L,8L)).isEmpty();
    }
    @Test void administratorNeedsNoProjectAssignmentAndOrdinaryOwnerCannotManage() {
        assertThat(memberships.findActiveProjectMemberRoles(504L,7L)).containsExactly("PROJECT_ADMIN");
        assertThat(roles.findEffectivePermissions(503L,17L)).contains(new ProjectPermission("TEAM","MANAGE",DataScope.PROJECT));
        assertThat(roles.findEffectivePermissions(503L,18L)).doesNotContain(new ProjectPermission("TEAM","MANAGE",DataScope.PROJECT));
        assertThat(memberships.lockAllProjectMembersInOrder(503L)).extracting(row->row.userId()).containsExactly(7L,8L);
        assertThat(systemRoles.listSystemRoleCodes(7L)).containsExactly("SUPER_ADMIN");
        assertThat(systemRoles.listSystemRoleCodes(8L)).containsExactly("EMPLOYEE");
    }
    @Test void companyManagementAndExternalMembersCannotGetProjectOrBackendPrivileges() {
        assertThat(roles.findEffectivePermissions(503L,19L)).isEmpty();
        assertThat(roles.findEffectivePermissions(503L,20L)).isEmpty();
        assertThatThrownBy(()->systemRoles.requireManagement(9L)).hasMessageContaining("超级管理员");
        assertThat(systemRoles.listSystemRoleCodes(9L)).containsExactly("EMPLOYEE");
    }
    @Test void disabledAccountsInactiveRolesAndArchivedProjectsLoseAllEffectiveCapabilities() {
        jdbc.update("UPDATE core_users SET status='DISABLED' WHERE id=7");
        assertThat(roles.findEffectivePermissions(503L,17L)).isEmpty();
        jdbc.update("UPDATE core_roles SET template_status='DISABLED' WHERE id=1");
        assertThat(roles.findEffectivePermissions(503L,18L)).isEmpty();
        jdbc.update("UPDATE core_roles SET template_status='ACTIVE' WHERE id=1");
        jdbc.update("UPDATE core_projects SET asset_status='ARCHIVED' WHERE id=503");
        assertThat(roles.findEffectivePermissions(503L,18L)).isEmpty();
    }
    @Test void previewAndDownloadUseTheSameCapabilitiesAsDataHub() {
        var preview = new ProjectPermission("FILE","PREVIEW",DataScope.PROJECT);
        var download = new ProjectPermission("FILE","DOWNLOAD",DataScope.PROJECT);
        assertThat(roles.findEffectivePermissions(503L,18L)).contains(preview,download);
        jdbc.update("INSERT INTO core_user_permission_denials VALUES(8,503,8,0),(8,503,9,0)");
        assertThat(authorization.isAllowed(8L,503L,"DATA_STEWARD_FILE_PREVIEW","PROJECT")).isFalse();
        assertThat(authorization.isAllowed(8L,503L,"DATA_STEWARD_FILE_DOWNLOAD","PROJECT")).isFalse();
        assertThat(roles.findEffectivePermissions(503L,18L)).doesNotContain(preview,download);
    }
    @Test void explicitDenialAndUnknownPermissionsAreNotLostDuringProjection() {
        jdbc.update("INSERT INTO core_user_permission_denials VALUES(8,503,6,0)");
        assertThat(roles.findEffectivePermissions(503L,18L)).doesNotContain(new ProjectPermission("FILE","UPLOAD",DataScope.PROJECT));
        assertThat(authorization.isAllowed(7L,503L,"UNKNOWN:WRITE","PROJECT")).isFalse();
        jdbc.update("INSERT INTO core_user_project_denials VALUES(8,503,0)");
        assertThat(roles.findEffectivePermissions(503L,18L)).isEmpty();
    }
    @Test void ordinaryProjectMemberGetsCanonicalCollabBimViewUntilExplicitDenial() {
        jdbc.update("INSERT INTO core_permissions VALUES(10,'BIM:VIEW_LIGHTWEIGHT:PROJECT','BIM view',0)");
        var view = new ProjectPermission("BIM","VIEW",DataScope.PROJECT);
        assertThat(authorization.isAllowed(8L,503L,"BIM:VIEW_LIGHTWEIGHT:PROJECT","PROJECT")).isTrue();
        assertThat(roles.findEffectivePermissions(503L,18L)).contains(view)
            .doesNotContain(new ProjectPermission("BIM","VIEW_LIGHTWEIGHT",DataScope.PROJECT));
        assertThat(roles.findEffectivePermissions(504L,18L)).doesNotContain(view);
        jdbc.update("INSERT INTO core_user_permission_denials VALUES(8,503,10,0)");
        assertThat(roles.findEffectivePermissions(503L,18L)).doesNotContain(view);
    }
}
