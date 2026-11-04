package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.fasterxml.jackson.databind.*;
import com.zaxxer.hikari.HikariDataSource;
import com.zhuoyu.delivery.core.auth.application.*;
import com.zhuoyu.delivery.core.auth.infrastructure.*;
import com.zhuoyu.delivery.core.auth.repository.*;
import com.zhuoyu.delivery.core.config.JwtProperties;
import com.zhuoyu.delivery.core.project.application.*;
import com.zhuoyu.delivery.core.project.repository.ProjectAccessRepository;
import com.zhuoyu.delivery.core.rbac.application.*;
import com.zhuoyu.delivery.core.rbac.repository.PermissionRepository;
import com.zhuoyu.delivery.core.systemrole.application.SystemRoleApplicationService;
import com.zhuoyu.delivery.core.systemrole.repository.SystemRoleRepository;
import com.zhuoyu.delivery.core.user.controller.CurrentUserController;
import com.zhuoyu.delivery.core.user.repository.UserAccountRepository;
import com.zhuoyu.delivery.collaboration.application.*;
import com.zhuoyu.delivery.collaboration.assetaccess.repository.JdbcAssetAccessSessionRepository;
import com.zhuoyu.delivery.collaboration.audit.*;
import com.zhuoyu.delivery.collaboration.config.*;
import com.zhuoyu.delivery.collaboration.controller.CollaborationController;
import com.zhuoyu.delivery.collaboration.file.*;
import com.zhuoyu.delivery.collaboration.identity.PhoneNumberNormalizer;
import com.zhuoyu.delivery.collaboration.membership.application.*;
import com.zhuoyu.delivery.collaboration.membership.domain.*;
import com.zhuoyu.delivery.collaboration.membership.repository.*;
import com.zhuoyu.delivery.collaboration.messaging.*;
import com.zhuoyu.delivery.collaboration.project.application.*;
import com.zhuoyu.delivery.collaboration.project.gateway.JdbcCoreProjectMembershipSource;
import com.zhuoyu.delivery.collaboration.project.repository.*;
import com.zhuoyu.delivery.collaboration.security.*;
import com.zhuoyu.delivery.collaboration.security.csrf.*;
import com.zhuoyu.delivery.collaboration.session.application.*;
import com.zhuoyu.delivery.collaboration.session.repository.*;
import com.zhuoyu.delivery.collaboration.webauth.*;
import com.zhuoyu.delivery.datasteward.asset.application.*;
import com.zhuoyu.delivery.datasteward.asset.controller.AssetController;
import com.zhuoyu.delivery.datasteward.asset.controller.StatisticsController;
import com.zhuoyu.delivery.datasteward.asset.controller.AssetQualityController;
import com.zhuoyu.delivery.datasteward.storage.StorageMigrationApplicationService;
import com.zhuoyu.delivery.datasteward.storage.StorageMigrationController;
import com.zhuoyu.delivery.datasteward.asset.repository.*;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import com.zhuoyu.delivery.integration.collaboration.*;
import com.zhuoyu.delivery.shared.exception.GlobalExceptionHandler;
import com.zhuoyu.delivery.visualization.engine.LightweightJobRepository;
import jakarta.servlet.http.Cookie;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;

/** Opt-in real MySQL + real authorization/services/controllers/JWT and browser-cookie identity. */
@EnabledIfEnvironmentVariable(named="SIMPLE_PERMISSIONS_FIXTURE",matches=".+")
class SimplePermissionsMysqlHttpIntegrationTest {
    static final ObjectMapper JSON=new ObjectMapper();static HikariDataSource source;static JdbcTemplate admin,jdbc;
    static String schema;static Path evidence;static long sequence=9_100_000;
    NamedParameterJdbcTemplate named;DataSourceTransactionManager manager;ProjectAuthorizationApplicationService authorization;
    ProjectAccessApplicationService projectAccess;SystemRoleApplicationService systemRoles;AssetApplicationService assets;
    CollaborationApplicationService collaboration;CollaborationWebAuthService webAuth;JdbcProjectMembershipRepository members;
    JdbcProjectRoleRepository collabRoles;ProjectTeamReconciliationService reconciliation;MockMvc http;JwtTokenProvider jwt;
    long administrator,employee,outsider,a,b,fileA,fileB,legacyRole;String password;
    @BeforeAll static void database() throws Exception {
        evidence=Path.of(System.getenv("SIMPLE_PERMISSIONS_FIXTURE"));var expected=JSON.readTree(evidence.resolve("fixture.json").toFile());
        var process=new ProcessBuilder("/Users/vc/.docker/bin/docker","inspect",expected.path("id").asText()).start();
        var actual=JSON.readTree(process.getInputStream()).get(0);
        if(process.waitFor()!=0 || !actual.path("Id").equals(expected.path("id")) || !actual.path("Image").equals(expected.path("image"))
            || !actual.path("NetworkSettings").path("Ports").equals(expected.path("ports"))
            || !actual.path("Config").path("Labels").path("com.zhuoyu.owner").asText().equals("simple-permissions-mysql-20261105"))
            throw new IllegalStateException("Owned private MySQL required");
        var port=expected.path("ports").path("3306/tcp").get(0);
        if(!port.path("HostIp").asText().equals("127.0.0.1") || port.path("HostPort").asInt()==3306)throw new IllegalStateException("Private dynamic port required");
        String password=JSON.readTree(evidence.resolve("private/credentials.json").toFile()).path("password").asText();
        String url="jdbc:mysql://127.0.0.1:"+port.path("HostPort").asText()+"/mysql?allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=UTC";
        admin=new JdbcTemplate(new DriverManagerDataSource(url,"root",password));schema="simple_permissions_"+UUID.randomUUID().toString().replace("-","");
        admin.execute("CREATE DATABASE `"+schema+"` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        source=new HikariDataSource();source.setJdbcUrl(url.replace("/mysql?","/"+schema+"?"));source.setUsername("root");source.setPassword(password);
        source.setMaximumPoolSize(6);source.setMinimumIdle(1);jdbc=new JdbcTemplate(source);
        Files.writeString(evidence.resolve("database.json"),JSON.writeValueAsString(Map.of("schema",schema,"server",admin.queryForMap("SELECT @@version AS version,@@server_uuid AS uuid"))));
        Flyway.configure().dataSource(source).locations("classpath:db/migration").target("118").load().migrate();
    }
    @AfterAll static void cleanup(){if(source!=null)source.close();if(admin!=null&&schema!=null)admin.execute("DROP DATABASE `"+schema+"`");}
    @AfterEach void clearIdentity(){SecurityContextHolder.clearContext();}
    @BeforeEach void fixture() {
        long id=sequence+=100;administrator=id+1;employee=id+2;outsider=id+3;a=id+10;b=id+11;fileA=id+20;fileB=id+21;legacyRole=id+30;
        named=new NamedParameterJdbcTemplate(source);manager=new DataSourceTransactionManager(source);password=UUID.randomUUID().toString();
        var encoder=new BCryptPasswordEncoder(4);String hash=encoder.encode(password);
        for(long user:List.of(administrator,employee,outsider))jdbc.update("INSERT INTO core_users(id,username,password_hash,display_name) VALUES (?,?,?,'权限隔离验收员工')",user,"permission-"+user,hash);
        for(long project:List.of(a,b))jdbc.update("INSERT INTO core_projects(id,code,name,industry_type) VALUES (?,?,?,'TEST')",project,"PERMISSION-"+project,"权限隔离项目-"+project);
        jdbc.update("INSERT INTO core_roles(id,code,name,template_status) VALUES (?,?, '旧空权限角色','ACTIVE')",legacyRole,"OLD-EMPTY-"+id);
        jdbc.update("INSERT INTO core_user_project_roles(user_id,project_id,role_id) VALUES (?,?,?)",employee,a,legacyRole);
        jdbc.update("INSERT INTO core_user_system_roles(user_id,system_role_id) SELECT ?,id FROM core_system_roles WHERE code='SUPER_ADMIN' AND deleted=0",administrator);
        jdbc.update("INSERT INTO core_user_system_roles(user_id,system_role_id) SELECT ?,id FROM core_system_roles WHERE code='COMPANY_MANAGEMENT' AND deleted=0",outsider);
        var locks=new AuthorizationMutationLockService(new JdbcAuthorizationMutationLockRepository(named));
        systemRoles=new SystemRoleApplicationService(new SystemRoleRepository(named),null,locks);
        ReflectionTestUtils.setField(systemRoles,"simpleProjectMembership",true);
        authorization=new ProjectAuthorizationApplicationService(new PermissionRepository(named),systemRoles,true);
        projectAccess=new ProjectAccessApplicationService(new ProjectAccessRepository(named),authorization,systemRoles);
        var users=new UserAccountRepository(named);var principal=new SecurityPrincipalAccessor(users);var webSessions=new JdbcWebSessionStore(named);
        var coreMembers=new JdbcCoreProjectMembershipSource(named);coreMembers.setSharedAuthorization(authorization,new SystemRoleRepository(named));
        members=new JdbcProjectMembershipRepository(named);collabRoles=new JdbcProjectRoleRepository(named);collabRoles.setSimplePermissions(new SimpleProjectPermissions(authorization));
        var spaces=new JdbcProjectSpaceRepository(named);var sessions=new JdbcWorkspaceSessionRepository(named);var viewers=new JdbcViewerSessionRepository(named);
        var clock=Clock.systemUTC();var codec=new CollaborationTokenCodec();var audit=new ProjectAuditService(new JdbcProjectAuditRepository(named));
        var invalidation=new ProjectSessionInvalidationService(sessions,viewers,new JdbcAssetAccessSessionRepository(named),clock);
        reconciliation=tx(new ProjectTeamReconciliationService(spaces,coreMembers,members,collabRoles,new CoreProjectRoleMapper(),audit,invalidation));
        var initializer=tx(new ProjectSpaceInitializationService(spaces,coreMembers,collabRoles,reconciliation,members,
            new ProjectDiscussionInitializer(new JdbcMessagingRepository(named,new MessagingPublicIdGenerator()))));
        var membershipGuard=new ProjectMembershipGuard(members);var archive=new JdbcArchivedProjectReadRepository(named);
        var csrf=new CsrfNonceService(new JdbcCsrfNonceRepository(named),codec,clock,manager);
        webAuth=tx(new CollaborationWebAuthService(users,new JdbcLobbySessionRepository(named),sessions,webSessions,csrf,encoder,codec,new PhoneNumberNormalizer(),clock));
        var properties=new CollaborationProperties();properties.setPublicBaseUrl("http://127.0.0.1:1");properties.setLegacyWorkspaceHeaderEnabled(false);
        var origin=new CollaborationOriginGuard(properties);var identity=new CollaborationHttpBoundWorkspaceIdentityProvider(webAuth,origin,properties);
        var messagingProperties=new CollaborationMessagingProperties();messagingProperties.setEnabled(false);var messaging=new CollaborationMessagingFeatureGate(messagingProperties);
        var bound=tx(new CollaborationBoundWorkspaceTransactionService(webSessions,users,spaces,projectAccess,members,collabRoles,sessions,archive,messaging,codec,clock));
        var team=new ProjectTeamWriteGuard(spaces,members,collabRoles,coreMembers,reconciliation,manager);team.setAuthorization(authorization);
        collaboration=tx(new CollaborationApplicationService(principal,projectAccess,authorization,users,webSessions,new LightweightJobRepository(named),null,null,
            sessions,viewers,spaces,initializer,reconciliation,team,membershipGuard,collabRoles,identity,archive,messaging,null,bound,codec,properties,clock,audit));
        var workspace=new WorkspaceAccessService(sessions,webSessions,users,projectAccess,spaces,reconciliation,membershipGuard,members,collabRoles,identity,archive,codec,clock);
        var files=new BimAssetRepository(named);var directories=new LogicalDirectoryRepository(named);
        assets=new AssetApplicationService(files,new AssetPathMappingRepository(named),null,null,null,null,null,null,null,null,null,new PermissionRepository(named),
            authorization,jdbc,null,principal,new ProjectContextApplicationService(projectAccess),null,null,directories,null,null,null,systemRoles);
        var transaction=new TransactionTemplate(manager);
        for(long project:List.of(a,b)) {
            long file=project==a?fileA:fileB;
            Long root=transaction.execute(ignored->{directories.ensureLegacyNasWorkspace(project,"隔离根目录",administrator);return directories.findActiveByPath(project,"").orElseThrow().id();});
            jdbc.update("INSERT INTO data_file_resources(id,project_id,asset_uuid,original_name,file_kind,size_bytes,storage_uri,storage_provider,logical_directory_id,logical_path) VALUES (?,?,UUID(),?,'DOCUMENT',12,?,'NAS',?,?)",file,project,"项目文件-"+file+".txt","nas:///isolated/permissions/"+file,root,"项目文件-"+file+".txt");
        }
        var jwtProperties=new JwtProperties();jwtProperties.setSecret(UUID.randomUUID().toString()+UUID.randomUUID());jwtProperties.setIssuer("isolated-permission-test");
        jwtProperties.setAccessTokenTtl(Duration.ofMinutes(10));jwtProperties.setRefreshTokenTtl(Duration.ofHours(1));jwt=new JwtTokenProvider(jwtProperties);
        var query=new UnifiedFileQueryService(workspace,new DataHubUnifiedFileQueryGatewayAdapter(named,new UnifiedFileOpaqueCodec()),collabRoles);
        var readScope=new ProjectAssetReadScope(authorization,projectAccess);
        var statistics=new StatisticsApplicationService(files);statistics.setProjectReadScope(readScope);
        var quality=new AssetQualityApplicationService(new AssetQualityRepository(named),files);quality.setProjectReadScope(readScope);
        var inventory=new StorageMigrationApplicationService(named,assets,null,null,manager,systemRoles,null);inventory.setProjectReadScope(readScope);
        http=MockMvcBuilders.standaloneSetup(new CurrentUserController(principal,null,projectAccess,null),new AssetController(principal,assets),
            new StatisticsController(principal,statistics),new AssetQualityController(principal,quality),new StorageMigrationController(principal,inventory),
            new CollaborationController(collaboration,properties),new CollaborationWebAuthController(webAuth,null,properties,origin),new UnifiedFileQueryController(query))
            .setControllerAdvice(new GlobalExceptionHandler()).addFilters(new JwtAuthenticationFilter(jwt,webSessions,users)).build();
    }
    @SuppressWarnings("unchecked") <T> T tx(T target){var proxy=new ProxyFactory(target);proxy.setProxyTargetClass(true);proxy.addAdvice(new TransactionInterceptor(manager,new AnnotationTransactionAttributeSource()));return (T)proxy.getProxy();}
    record Login(Cookie cookie,String bearer) {}
    Login login(long user) throws Exception {
        SecurityContextHolder.clearContext();
        var result=http.perform(post("/api/collaboration/auth/password-login").header("Origin","http://127.0.0.1:1")
            .contentType("application/json").content(JSON.writeValueAsString(Map.of("loginName","permission-"+user,"password",password))))
            .andExpect(status().isOk()).andReturn();
        String setCookie=result.getResponse().getHeader("Set-Cookie");String raw=setCookie.substring(setCookie.indexOf('=')+1,setCookie.indexOf(';'));
        var lobby=webAuth.requireLobbyUser(raw);var bearer=jwt.issueTokens(user,"permission-"+user,a,lobby.accountAuthVersion(),lobby.webSessionId()).accessToken();
        return new Login(new Cookie(CollaborationWebAuthController.LOBBY_COOKIE,raw),bearer);
    }
    void enter(Login login,long project){collaboration.enterBoundProject(webAuth.requireLobbyUser(login.cookie().getValue()),project);}
    MvcResult getAs(Login login,String path,boolean collaboration) throws Exception {
        SecurityContextHolder.clearContext();try {
            var request=get(path);if(collaboration)request.cookie(login.cookie());else request.header("Authorization","Bearer "+login.bearer());
            return http.perform(request).andReturn();
        }finally {SecurityContextHolder.clearContext();}
    }
    JsonNode ok(Login login,String path,boolean collaboration) throws Exception {var result=getAs(login,path,collaboration);assertThat(result.getResponse().getStatus()).withFailMessage("%s: %s",path,result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).isEqualTo(200);return JSON.readTree(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).path("data");}
    void denied(Login login,String path,boolean collaboration) throws Exception {var result=getAs(login,path,collaboration);assertThat(result.getResponse().getStatus()).withFailMessage("Denied endpoint leaked or failed: %s %s",path,result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).isBetween(400,499);}
    String root(long project){return "/api/collaboration/projects/"+project+"/files-v2/root";}
    String context(long project){return "/api/collaboration/projects/"+project+"/context";}
    String files(long project){return "/api/data-steward/assets/files?projectId="+project;}
    String statistics(long project){return "/api/data-steward/assets/statistics?projectId="+project;}
    String quality(long project){return "/api/data-steward/assets/quality/overview?projectId="+project;}
    String inventory(long project){return "/api/data-steward/projects/"+project+"/storage-objectification-inventory";}
    @Test void currentProjectHomeShowsRealCountsWithoutLegacyAdminGrants() throws Exception {
        var adminLogin=login(administrator);
        assertThat(ok(adminLogin,statistics(a),false).path("fileCount").asInt()).isEqualTo(1);
        assertThat(ok(adminLogin,statistics(a),false).path("totalSizeBytes").asLong()).isEqualTo(12);
        assertThat(ok(adminLogin,quality(a),false).path("missingChecksumCount").asLong()).isEqualTo(1);
        assertThat(ok(adminLogin,inventory(a),false).path("totalFiles").asLong()).isEqualTo(1);
        assertThat(ok(adminLogin,"/api/data-steward/storage-objectification-coverage",false).path("projects").toString()).contains("PERMISSION-"+a,"PERMISSION-"+b);
        jdbc.update("INSERT INTO data_asset_nonstandard_directories(root_path,directory_name,nas_path,risk_type,created_by) VALUES ('/isolated','unassigned',?,'UNKNOWN',?)","/isolated/"+a,administrator);
        assertThat(ok(adminLogin,quality(a),false).path("nonstandardPendingCount").asLong()).isZero();
        jdbc.update("UPDATE core_projects SET asset_status='ARCHIVED' WHERE id=?",b);
        denied(adminLogin,statistics(b),false);denied(adminLogin,quality(b),false);denied(adminLogin,inventory(b),false);
        assertThat(ok(adminLogin,"/api/data-steward/storage-objectification-coverage",false).path("projects").toString()).doesNotContain("PERMISSION-"+b);
    }
    @Test void currentGovernanceReadsRejectOtherProjectsGlobalEmployeeAndRevokedMembership() throws Exception {
        var login=login(employee);
        assertThat(ok(login,statistics(a),false).path("fileCount").asInt()).isEqualTo(1);
        assertThat(ok(login,quality(a),false).path("missingChecksumCount").asLong()).isEqualTo(1);
        assertThat(ok(login,inventory(a),false).path("totalFiles").asLong()).isEqualTo(1);
        for(String path:List.of(statistics(b),quality(b),inventory(b),"/api/data-steward/assets/statistics",
            "/api/data-steward/assets/quality/overview","/api/data-steward/storage-objectification-inventory",
            "/api/data-steward/storage-objectification-coverage"))denied(login,path,false);
        jdbc.update("UPDATE core_user_project_roles SET deleted=1 WHERE user_id=? AND project_id=?",employee,a);
        denied(login,statistics(a),false);denied(login,quality(a),false);denied(login,inventory(a),false);
    }
    @Test void emptyPlatformAdministratorReceivesActualZeroCounts() throws Exception {
        var login=login(administrator);
        // Only the freshly-created private schema is touched; no formal project is altered.
        jdbc.update("UPDATE core_projects SET deleted=1");
        assertThat(ok(login,"/api/data-steward/assets/statistics",false).path("fileCount").asInt()).isZero();
        assertThat(ok(login,"/api/data-steward/assets/statistics",false).path("projectCount").asInt()).isZero();
        assertThat(ok(login,"/api/data-steward/assets/quality/overview",false).path("missingChecksumCount").asLong()).isZero();
        assertThat(ok(login,"/api/data-steward/storage-objectification-inventory",false).path("totalProjects").asLong()).isZero();
        assertThat(ok(login,"/api/data-steward/storage-objectification-coverage",false).path("summary").path("totalFiles").asLong()).isZero();
    }
    @Test void administratorCanSeeEveryActiveProjectAndFileWithoutLegacyProjectRoleRows() throws Exception {
        var adminLogin=login(administrator);
        assertThat(projectAccess.listAccessibleProjects(administrator)).extracting(p->p.id()).contains(a,b);
        assertThat(ok(adminLogin,"/api/core/projects",false).toString()).contains("PERMISSION-"+a,"PERMISSION-"+b);
        // Regression: a valid global administrator must not need redundant legacy project-role grants.
        assertThat(ok(adminLogin,"/api/data-steward/assets/projects",false).toString()).contains("PERMISSION-"+a,"PERMISSION-"+b);
        assertThat(ok(adminLogin,files(b),false).toString()).contains("项目文件-"+fileB);
        ok(adminLogin,"/api/data-steward/assets/files/"+fileB,false);
        enter(adminLogin,b);ok(adminLogin,context(b),true);ok(adminLogin,root(b),true);
        // Compatibility overload remains membership-scoped; no old-mode global access is introduced.
        assertThat(new BimAssetRepository(named).listProjects(administrator,null)).isEmpty();
        assertThat(new BimAssetRepository(named).listFileById(administrator,fileB)).isEmpty();
        jdbc.update("UPDATE core_projects SET asset_status='ARCHIVED' WHERE id=?",b);
        assertThat(ok(adminLogin,"/api/data-steward/assets/projects",false).toString()).doesNotContain("PERMISSION-"+b);
        assertThat(ok(adminLogin,"/api/data-steward/assets/files",false).toString()).doesNotContain("项目文件-"+fileB);
        denied(adminLogin,files(b),false);denied(adminLogin,"/api/data-steward/assets/files/"+fileB,false);denied(adminLogin,root(b),true);
    }
    @Test void firstEmployeeEntryUsesCoreMembershipEvenWithEmptyLegacyRoleAndNoCollabRows() throws Exception {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM collab_project_members WHERE project_id=?",Long.class,a)).isZero();
        var employeeLogin=login(employee);assertThat(projectAccess.listAccessibleProjects(employee)).extracting(p->p.id()).containsExactly(a);
        assertThat(ok(employeeLogin,"/api/core/projects",false).toString()).contains("PERMISSION-"+a).doesNotContain("PERMISSION-"+b);
        assertThat(ok(employeeLogin,"/api/data-steward/assets/projects",false).toString()).contains("PERMISSION-"+a).doesNotContain("PERMISSION-"+b);
        assertThat(ok(employeeLogin,files(a),false).toString()).contains("项目文件-"+fileA);
        enter(employeeLogin,a);
        assertThat(ok(employeeLogin,context(a),true).path("roleCode").asText()).isEqualTo("EMPLOYEE");
        assertThat(ok(employeeLogin,root(a),true).toString()).contains("项目文件-"+fileA);
        denied(employeeLogin,"/api/data-steward/assets/files",false);
        denied(employeeLogin,files(b),false);denied(employeeLogin,"/api/data-steward/assets/files/"+fileB,false);denied(employeeLogin,root(b),true);
        assertThat(authorization.isAllowed(employee,a,"CORE_PROJECT_ROLE_MANAGE","PROJECT")).isFalse();
        assertThat(authorization.isAllowed(employee,a,"FILE:UPLOAD","PROJECT")).isTrue();
        assertThat(authorization.isAllowed(employee,a,"DATA_STEWARD_FILE_PREVIEW","PROJECT")).isTrue();
        assertThat(authorization.isAllowed(employee,a,"DATA_STEWARD_FILE_DOWNLOAD","PROJECT")).isTrue();
        assertThat(authorization.isAllowed(administrator,a,"UNRECOGNIZED_PERMISSION","PROJECT")).isFalse();
    }
    @Test void removedMembershipRevokesAlreadyIssuedCookieWorkspaceAndBothFileSurfaces() throws Exception {
        var login=login(employee);enter(login,a);ok(login,root(a),true);
        jdbc.update("UPDATE core_user_project_roles SET deleted=1 WHERE user_id=? AND project_id=?",employee,a);
        assertThat(projectAccess.listAccessibleProjects(employee)).isEmpty();denied(login,files(a),false);denied(login,root(a),true);denied(login,context(a),true);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM collab_workspace_sessions WHERE project_id=? AND user_id=? AND status='ACTIVE'",Long.class,a,employee)).isZero();
    }
    @Test void accountVersionAndDisabledAccountInvalidateExistingBearerAndCookie() throws Exception {
        var login=login(employee);enter(login,a);ok(login,root(a),true);
        jdbc.update("UPDATE core_users SET auth_version=auth_version+1 WHERE id=?",employee);
        denied(login,"/api/core/projects",false);denied(login,files(a),false);denied(login,root(a),true);
        var renewed=login(employee);enter(renewed,a);ok(renewed,root(a),true);
        jdbc.update("UPDATE core_users SET status='DISABLED' WHERE id=?",employee);
        denied(renewed,"/api/core/projects",false);denied(renewed,root(a),true);
    }
    @Test void archivedProjectsAndInactiveCoreRolesNeverRetainCollabReadException() throws Exception {
        var login=login(employee);enter(login,a);
        jdbc.update("UPDATE core_projects SET asset_status='ARCHIVED' WHERE id=?",a);
        assertThat(projectAccess.listAccessibleProjects(employee)).isEmpty();denied(login,root(a),true);denied(login,files(a),false);
        jdbc.update("UPDATE core_projects SET asset_status='ACTIVE' WHERE id=?",a);enter(login,a);
        jdbc.update("UPDATE core_roles SET template_status='DISABLED' WHERE id=?",legacyRole);
        denied(login,root(a),true);denied(login,files(a),false);
    }
    @Test void companyManagementAndStaleCollabOwnerCannotGrantMembershipOrManagement() throws Exception {
        var login=login(employee);enter(login,a);var member=members.findActiveByProjectAndUser(a,employee).orElseThrow();
        var owner=collabRoles.requireByCode(a,"PROJECT_OWNER");
        new TransactionTemplate(manager).execute(ignored->{collabRoles.assignIfAbsent(a,member.id(),owner.id(),administrator);return null;});
        enter(login,a);assertThat(ok(login,context(a),true).path("roleCode").asText()).isEqualTo("EMPLOYEE");ok(login,root(a),true);
        assertThat(collabRoles.findEffectivePermissions(a,member.id())).doesNotContain(new ProjectPermission("TEAM","MANAGE",DataScope.PROJECT));
        var outsiderLogin=login(outsider);assertThat(projectAccess.listAccessibleProjects(outsider)).isEmpty();
        assertThatThrownBy(()->enter(outsiderLogin,a)).isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
        denied(outsiderLogin,files(a),false);denied(outsiderLogin,root(a),true);
    }
    @Test void retainedExplicitReadDenialAndItsRemovalAgreeAcrossBothPlatforms() throws Exception {
        var login=login(employee);enter(login,a);ok(login,root(a),true);
        jdbc.update("INSERT INTO core_user_permission_denials(user_id,project_id,permission_id,reason,created_by,updated_by) SELECT ?,?,id,'isolated retained restriction',?,? FROM core_permissions WHERE code='DATA_STEWARD_FILE_READ' AND deleted=0",employee,a,administrator,administrator);
        denied(login,files(a),false);denied(login,root(a),true);
        assertThat(authorization.isAllowed(employee,a,"FILE:VIEW:PROJECT","PROJECT")).isFalse();
        jdbc.update("UPDATE core_user_permission_denials SET deleted=1,revoked_at=CURRENT_TIMESTAMP,revoked_by=? WHERE user_id=? AND project_id=?",administrator,employee,a);
        assertThat(ok(login,files(a),false).toString()).contains("项目文件-"+fileA);ok(login,root(a),true);
    }
}
