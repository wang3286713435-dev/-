package com.zhuoyu.delivery.collaboration.portal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class JdbcCollaborationPortalRepositoryTest {

    private NamedParameterJdbcTemplate jdbcTemplate;
    private JdbcCollaborationPortalRepository repository;

    @BeforeEach
    void setUp() {
        var dataSource = new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
            "sa",
            ""
        );
        jdbcTemplate = new NamedParameterJdbcTemplate(dataSource);
        createSchema();
        repository = new JdbcCollaborationPortalRepository(jdbcTemplate);
    }

    @Test
    void internalLobbyIsRootedInCoreAuthorizationAndIncludesUninitializedProjects() {
        insertProject(503L, "P-A", 3, null, "甲项目", "ACTIVE", false);
        insertProject(504L, "P-B", "乙项目", "ACTIVE", false);
        insertProject(505L, "P-C", 5, "CT", "丙项目", "ACTIVE", false);
        insertProject(506L, "P-D", "丁项目", "ACTIVE", false);
        insertSpace(503L, "ACTIVE");
        insertSpace(504L, "ACTIVE");
        insertSpace(505L, "DISABLED");
        insertMember(81L, 503L, 7L, "ACTIVE");
        insertMember(82L, 504L, 7L, "DISABLED");
        insertMember(83L, 504L, 8L, "ACTIVE");
        insertMember(84L, 505L, 7L, "ACTIVE");
        insertCoreAccess(503L, 7L);
        insertCoreAccess(504L, 8L);
        insertCoreAccess(506L, 7L);
        insertRole(901L, 503L, "PROJECT_OWNER", "项目负责人", "ACTIVE");
        insertRole(902L, 503L, "BIM_MANAGER", "BIM负责人", "ACTIVE");
        assignRole(503L, 81L, 901L);
        assignRole(503L, 81L, 902L);

        assertThat(repository.findInternalProjectsForUser(7L))
            .containsExactly(
                new PortalDtos.ProjectSummary(
                    503L,
                    "3",
                    "甲项目",
                    java.util.List.of("项目负责人", "BIM负责人")
                ),
                new PortalDtos.ProjectSummary(506L, "P-D", "丁项目", java.util.List.of())
            );
        assertThat(repository.findInternalProjectsForUser(8L))
            .extracting(PortalDtos.ProjectSummary::projectId)
            .containsExactly(504L);
    }

    @Test
    void internalLobbyHidesAStaleCollaborationMembershipAfterCoreProjectAccessIsRemoved() {
        insertProject(503L, "P-A", "甲项目", "ACTIVE", false);
        insertSpace(503L, "ACTIVE");
        insertMember(81L, 503L, 7L, "ACTIVE");

        assertThat(repository.findInternalProjectsForUser(7L)).isEmpty();
    }

    @Test
    void reconciliationCandidatesContainOnlyActiveInternalMembersInActiveSpaces() {
        insertSpace(503L, "ACTIVE");
        insertSpace(504L, "ACTIVE");
        insertSpace(505L, "ACTIVE");
        insertSpace(506L, "DISABLED");
        insertMember(81L, 503L, 7L, null, "INTERNAL", "ACTIVE");
        insertMember(82L, 504L, 7L, null, "INTERNAL", "DISABLED");
        insertMember(83L, 505L, 7L, null, "EXTERNAL", "ACTIVE");
        insertMember(84L, 506L, 7L, null, "INTERNAL", "ACTIVE");

        assertThat(repository.findActiveInternalMembershipProjectIdsForUser(7L))
            .containsExactly(503L);
    }

    @Test
    void externalLobbyUsesOnlyActiveExternalMembershipsFromActivatedInvitations() {
        insertProject(503L, "P-A", 3, "CT", "甲项目", "ACTIVE", false);
        insertProject(504L, "P-B", "乙项目", "ACTIVE", false);
        insertSpace(503L, "ACTIVE");
        insertSpace(504L, "ACTIVE");
        insertMember(81L, 503L, 7L, null, "EXTERNAL", "ACTIVE");
        insertMember(82L, 504L, 7L, null, "EXTERNAL", "DISABLED");
        insertRole(901L, 503L, "EXTERNAL_PARTICIPANT", "外部参与方", "ACTIVE");
        assignRole(503L, 81L, 901L);

        assertThat(repository.findExternalProjectsForUser(7L))
            .containsExactly(new PortalDtos.ProjectSummary(
                503L, "CT-3", "甲项目", java.util.List.of("外部参与方")
            ));
    }

    @Test
    void membersAreProjectScopedAndExposeOnlyMaskedPhoneNumbers() {
        insertUser(7L, "李负责人", "13800138000");
        insertUser(8L, "王顾问", "+8613900139000");
        insertUnit(301L, 503L, "建设单位", "OWNER", "ACTIVE");
        insertUnit(302L, 504L, "设计单位", "DESIGN", "ACTIVE");
        insertMember(81L, 503L, 7L, 301L, "INTERNAL", "ACTIVE");
        insertMember(82L, 504L, 8L, 302L, "EXTERNAL", "ACTIVE");
        insertRole(901L, 503L, "PROJECT_OWNER", "项目负责人", "ACTIVE");
        insertRole(902L, 504L, "EXTERNAL_PARTICIPANT", "外部参与方", "ACTIVE");
        assignRole(503L, 81L, 901L);
        assignRole(504L, 82L, 902L);

        assertThat(repository.findProjectMembers(503L))
            .containsExactly(new PortalDtos.ProjectMember(
                81L,
                7L,
                "李负责人",
                "138****8000",
                "INTERNAL",
                301L,
                "建设单位",
                java.util.List.of(901L),
                java.util.List.of("项目负责人"),
                "ACTIVE",
                1L
            ));
    }

    @Test
    void directoryRowsExposeOnlyThePersistedProjectMemberPublicId() {
        insertUser(7L, "李负责人", "13800138000");
        insertMember(81L, 503L, 7L, null, "INTERNAL", "ACTIVE");
        jdbcTemplate.getJdbcTemplate().update(
            "UPDATE collab_project_members SET public_id = ? WHERE id = ?",
            "mbr_persisted_opaque",
            81L
        );

        assertThat(repository.findProjectDirectoryRows(503L))
            .singleElement()
            .satisfies(row -> {
                assertThat(row.member().memberId()).isEqualTo(81L);
                assertThat(row.member().userId()).isEqualTo(7L);
                assertThat(row.memberPublicId()).isEqualTo("mbr_persisted_opaque");
            });
    }

    @Test
    void directoryRowsExposeTheCurrentCoreUserStatusSeparatelyFromMembershipStatus() {
        insertUser(7L, "李负责人", "13800138000");
        insertMember(81L, 503L, 7L, null, "INTERNAL", "ACTIVE");
        jdbcTemplate.getJdbcTemplate().update(
            "UPDATE core_users SET status = ? WHERE id = ?",
            "DISABLED",
            7L
        );

        assertThat(repository.findProjectDirectoryRows(503L))
            .singleElement()
            .satisfies(row -> {
                assertThat(row.member().status()).isEqualTo("ACTIVE");
                assertThat(row.userStatus()).isEqualTo("DISABLED");
            });
    }

    @Test
    void rolesContainOnlyRequestedProjectPermissionsAndSupportEveryDataScope() {
        insertRole(901L, 503L, "PROJECT_OWNER", "项目负责人", "ACTIVE");
        jdbcTemplate.getJdbcTemplate().update(
            "UPDATE collab_roles SET description = ?, role_type = ? WHERE id = ?",
            "由项目管理平台负责人自动对齐",
            "SYSTEM",
            901L
        );
        insertRole(902L, 504L, "PROJECT_OWNER", "乙项目负责人", "ACTIVE");
        insertPermission(503L, 901L, "TASK", "READ_SELF", "SELF");
        insertPermission(503L, 901L, "TASK", "READ_UNIT", "UNIT");
        insertPermission(503L, 901L, "DESIGN", "READ_DISCIPLINE", "DISCIPLINE");
        insertPermission(503L, 901L, "FILE", "READ_SHARED", "SHARED");
        insertPermission(503L, 901L, "TEAM", "MANAGE", "PROJECT");
        insertPermission(504L, 902L, "TEAM", "MANAGE", "PROJECT");

        assertThat(repository.findProjectRoles(503L))
            .containsExactly(new PortalDtos.ProjectRole(
                901L,
                "PROJECT_OWNER",
                "项目负责人",
                "由项目管理平台负责人自动对齐",
                "SYSTEM",
                "ACTIVE",
                true,
                java.util.List.of(
                    new PortalDtos.RolePermission("TASK", "READ_SELF", "SELF"),
                    new PortalDtos.RolePermission("TASK", "READ_UNIT", "UNIT"),
                    new PortalDtos.RolePermission("DESIGN", "READ_DISCIPLINE", "DISCIPLINE"),
                    new PortalDtos.RolePermission("FILE", "READ_SHARED", "SHARED"),
                    new PortalDtos.RolePermission("TEAM", "MANAGE", "PROJECT")
                )
            ));
    }

    @Test
    void unitsUseTheV48FlatProjectShapeWithoutCrossProjectRows() {
        insertUnit(301L, 503L, "建设单位", "OWNER", "ACTIVE");
        insertUnit(302L, 503L, "旧设计单位", "DESIGN", "DISABLED");
        insertUnit(303L, 504L, "乙项目施工单位", "CONSTRUCTION", "ACTIVE");

        assertThat(repository.findProjectUnits(503L))
            .containsExactly(
                new PortalDtos.ProjectUnit(301L, "建设单位", "OWNER", "ACTIVE"),
                new PortalDtos.ProjectUnit(302L, "旧设计单位", "DESIGN", "DISABLED")
            );
    }

    private void createSchema() {
        jdbcTemplate.getJdbcTemplate().execute("""
            CREATE TABLE core_projects (
                id BIGINT PRIMARY KEY,
                code VARCHAR(64) NOT NULL,
                project_sequence_no INT,
                project_code_prefix VARCHAR(64),
                name VARCHAR(255) NOT NULL,
                status VARCHAR(32) NOT NULL,
                deleted TINYINT NOT NULL
            )
            """);
        jdbcTemplate.getJdbcTemplate().execute("""
            CREATE TABLE core_users (
                id BIGINT PRIMARY KEY,
                display_name VARCHAR(128) NOT NULL,
                phone_number VARCHAR(32),
                status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE'
            )
            """);
        jdbcTemplate.getJdbcTemplate().execute("""
            CREATE TABLE core_roles (
                id BIGINT PRIMARY KEY,
                deleted TINYINT NOT NULL
            )
            """);
        jdbcTemplate.getJdbcTemplate().execute("""
            CREATE TABLE core_user_project_roles (
                id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                user_id BIGINT NOT NULL,
                project_id BIGINT NOT NULL,
                role_id BIGINT NOT NULL,
                deleted TINYINT NOT NULL
            )
            """);
        jdbcTemplate.getJdbcTemplate().update("INSERT INTO core_roles(id, deleted) VALUES (1, 0)");
        jdbcTemplate.getJdbcTemplate().execute("""
            CREATE TABLE collab_project_spaces (
                id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                project_id BIGINT NOT NULL,
                status VARCHAR(16) NOT NULL
            )
            """);
        jdbcTemplate.getJdbcTemplate().execute("""
            CREATE TABLE collab_units (
                id BIGINT PRIMARY KEY,
                project_id BIGINT NOT NULL,
                code VARCHAR(64) NOT NULL,
                name VARCHAR(255) NOT NULL,
                unit_type VARCHAR(32) NOT NULL,
                status VARCHAR(16) NOT NULL
            )
            """);
        jdbcTemplate.getJdbcTemplate().execute("""
            CREATE TABLE collab_project_members (
                id BIGINT PRIMARY KEY,
                project_id BIGINT NOT NULL,
                user_id BIGINT NOT NULL,
                unit_id BIGINT,
                member_type VARCHAR(16) NOT NULL DEFAULT 'INTERNAL',
                status VARCHAR(16) NOT NULL,
                auth_version BIGINT NOT NULL DEFAULT 1,
                public_id VARCHAR(64),
                invited_by BIGINT,
                joined_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
            )
            """);
        jdbcTemplate.getJdbcTemplate().execute("""
            CREATE TABLE collab_roles (
                id BIGINT PRIMARY KEY,
                project_id BIGINT NOT NULL,
                code VARCHAR(64) NOT NULL,
                name VARCHAR(128) NOT NULL,
                description VARCHAR(512),
                role_type VARCHAR(16) NOT NULL DEFAULT 'SYSTEM',
                status VARCHAR(16) NOT NULL
            )
            """);
        jdbcTemplate.getJdbcTemplate().execute("""
            CREATE TABLE collab_member_roles (
                id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                project_id BIGINT NOT NULL,
                member_id BIGINT NOT NULL,
                role_id BIGINT NOT NULL,
                assigned_by BIGINT NOT NULL DEFAULT 1
            )
            """);
        jdbcTemplate.getJdbcTemplate().execute("""
            CREATE TABLE collab_role_permissions (
                id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                project_id BIGINT NOT NULL,
                role_id BIGINT NOT NULL,
                module_code VARCHAR(64) NOT NULL,
                action_code VARCHAR(64) NOT NULL,
                data_scope VARCHAR(32) NOT NULL
            )
            """);
    }

    private void insertProject(Long id, String code, String name, String status, boolean deleted) {
        insertProject(id, code, null, null, name, status, deleted);
    }

    private void insertProject(
        Long id,
        String code,
        Integer sequence,
        String prefix,
        String name,
        String status,
        boolean deleted
    ) {
        jdbcTemplate.getJdbcTemplate().update(
            """
            INSERT INTO core_projects(
                id, code, project_sequence_no, project_code_prefix, name, status, deleted
            ) VALUES (?, ?, ?, ?, ?, ?, ?)
            """,
            id, code, sequence, prefix, name, status, deleted ? 1 : 0
        );
    }

    private void insertSpace(Long projectId, String status) {
        jdbcTemplate.getJdbcTemplate().update(
            "INSERT INTO collab_project_spaces(project_id, status) VALUES (?, ?)",
            projectId, status
        );
    }

    private void insertMember(Long id, Long projectId, Long userId, String status) {
        insertMember(id, projectId, userId, null, "INTERNAL", status);
    }

    private void insertCoreAccess(Long projectId, Long userId) {
        jdbcTemplate.getJdbcTemplate().update(
            "INSERT INTO core_user_project_roles(user_id, project_id, role_id, deleted) VALUES (?, ?, 1, 0)",
            userId,
            projectId
        );
    }

    private void insertMember(
        Long id,
        Long projectId,
        Long userId,
        Long unitId,
        String memberType,
        String status
    ) {
        jdbcTemplate.getJdbcTemplate().update(
            """
            INSERT INTO collab_project_members(id, project_id, user_id, unit_id, member_type, status)
            VALUES (?, ?, ?, ?, ?, ?)
            """,
            id, projectId, userId, unitId, memberType, status
        );
    }

    private void insertUser(Long id, String displayName, String phoneNumber) {
        jdbcTemplate.getJdbcTemplate().update(
            "INSERT INTO core_users(id, display_name, phone_number) VALUES (?, ?, ?)",
            id, displayName, phoneNumber
        );
    }

    private void insertUnit(Long id, Long projectId, String name, String type, String status) {
        jdbcTemplate.getJdbcTemplate().update(
            "INSERT INTO collab_units(id, project_id, code, name, unit_type, status) VALUES (?, ?, ?, ?, ?, ?)",
            id, projectId, "UNIT-" + id, name, type, status
        );
    }

    private void insertRole(Long id, Long projectId, String code, String name, String status) {
        jdbcTemplate.getJdbcTemplate().update(
            "INSERT INTO collab_roles(id, project_id, code, name, status) VALUES (?, ?, ?, ?, ?)",
            id, projectId, code, name, status
        );
    }

    private void assignRole(Long projectId, Long memberId, Long roleId) {
        jdbcTemplate.getJdbcTemplate().update(
            "INSERT INTO collab_member_roles(project_id, member_id, role_id) VALUES (?, ?, ?)",
            projectId, memberId, roleId
        );
    }

    private void insertPermission(
        Long projectId,
        Long roleId,
        String module,
        String action,
        String dataScope
    ) {
        jdbcTemplate.getJdbcTemplate().update(
            """
            INSERT INTO collab_role_permissions(project_id, role_id, module_code, action_code, data_scope)
            VALUES (?, ?, ?, ?, ?)
            """,
            projectId, roleId, module, action, dataScope
        );
    }
}
