package com.zhuoyu.delivery.collaboration.membership.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.EnumSet;
import java.util.List;
import org.junit.jupiter.api.Test;

class DefaultProjectRoleCatalogTest {

    private static final List<SystemRoleCode> M1_FILE_MANAGER_ROLES = List.of(
        SystemRoleCode.PROJECT_OWNER,
        SystemRoleCode.DISCIPLINE_LEAD,
        SystemRoleCode.PARTICIPANT,
        SystemRoleCode.REVIEWER,
        SystemRoleCode.DOCUMENT_CONTROLLER,
        SystemRoleCode.BIM_LEAD
    );

    private static final List<String> FILE_MANAGER_ACTIONS = List.of(
        "CREATE_DIR", "UPLOAD", "UPLOAD_VERSION", "COPY",
        "MOVE", "RENAME", "SWITCH_CURRENT", "TRASH", "RESTORE", "ZIP"
    );

    @Test
    void catalogDefinesEightConservativeSystemRolesWithActionAndDataScope() {
        var templates = DefaultProjectRoleCatalog.templates();

        assertThat(templates)
            .extracting(RoleTemplate::code)
            .containsExactlyElementsOf(EnumSet.allOf(SystemRoleCode.class));
        assertThat(templates).allSatisfy(template -> assertThat(template.permissions()).isNotEmpty());
        assertThat(DefaultProjectRoleCatalog.template(SystemRoleCode.PROJECT_OWNER).permissions())
            .contains(new ProjectPermission("TEAM", "MANAGE", DataScope.PROJECT));
        assertThat(DefaultProjectRoleCatalog.template(SystemRoleCode.OBSERVER).permissions())
            .allSatisfy(permission -> {
                assertThat(permission.actionCode()).isEqualTo("VIEW");
                assertThat(permission.dataScope()).isEqualTo(DataScope.SHARED);
            });
    }

    @Test
    void participantGetsApprovedProjectScopedFileAndBimCapabilities() {
        assertThat(assetPermissions(SystemRoleCode.PARTICIPANT)).containsExactlyInAnyOrder(
            permission("FILE", "VIEW"),
            permission("FILE", "PREVIEW"),
            permission("FILE", "DOWNLOAD"),
            permission("FILE", "CREATE_DIR"),
            permission("FILE", "UPLOAD"),
            permission("FILE", "UPLOAD_VERSION"),
            permission("FILE", "COPY"),
            permission("FILE", "MOVE"),
            permission("FILE", "RENAME"),
            permission("FILE", "SWITCH_CURRENT"),
            permission("FILE", "TRASH"),
            permission("FILE", "RESTORE"),
            permission("FILE", "ZIP"),
            permission("BIM", "VIEW"),
            permission("BIM", "DOWNLOAD"),
            permission("BIM", "CREATE"),
            permission("BIM", "UPLOAD_VERSION")
        );
    }

    @Test
    void projectOwnerGetsParticipantAssetCapabilitiesAndProtectedActions() {
        assertThat(DefaultProjectRoleCatalog.template(SystemRoleCode.PROJECT_OWNER).permissions()).contains(
            permission("FILE", "VIEW"),
            permission("FILE", "PREVIEW"),
            permission("FILE", "DOWNLOAD"),
            permission("BIM", "VIEW"),
            permission("BIM", "DOWNLOAD"),
            permission("BIM", "CREATE"),
            permission("BIM", "UPLOAD_VERSION"),
            permission("BUSINESS", "VIEW"),
            permission("BUSINESS", "EDIT"),
            permission("BIM", "MOVE_NODE"),
            permission("BIM", "ARCHIVE"),
            permission("BIM", "RESTORE")
        );
    }

    @Test
    void externalParticipantGetsNoDefaultFileOrBimCapability() {
        assertThat(assetPermissions(SystemRoleCode.EXTERNAL_PARTICIPANT)).isEmpty();
    }

    @Test
    void internalSystemRolesGetExactProjectScopedFileManagerActions() {
        M1_FILE_MANAGER_ROLES.forEach(roleCode -> {
            List<ProjectPermission> permissions = fileManagerPermissions(roleCode);

            assertThat(permissions)
                .extracting(ProjectPermission::actionCode)
                .containsExactlyInAnyOrderElementsOf(FILE_MANAGER_ACTIONS);
            assertThat(permissions)
                .allSatisfy(permission -> assertThat(permission.dataScope())
                    .isEqualTo(DataScope.PROJECT));
        });

        assertThat(fileManagerPermissions(SystemRoleCode.OBSERVER)).isEmpty();
        assertThat(fileManagerPermissions(SystemRoleCode.EXTERNAL_PARTICIPANT)).isEmpty();
    }

    private List<ProjectPermission> assetPermissions(SystemRoleCode roleCode) {
        return DefaultProjectRoleCatalog.template(roleCode).permissions().stream()
            .filter(permission -> "FILE".equals(permission.moduleCode()) || "BIM".equals(permission.moduleCode()))
            .toList();
    }

    private List<ProjectPermission> fileManagerPermissions(SystemRoleCode roleCode) {
        return DefaultProjectRoleCatalog.template(roleCode).permissions().stream()
            .filter(permission -> "FILE".equals(permission.moduleCode()))
            .filter(permission -> FILE_MANAGER_ACTIONS.contains(permission.actionCode()))
            .toList();
    }

    private ProjectPermission permission(String moduleCode, String actionCode) {
        return new ProjectPermission(moduleCode, actionCode, DataScope.PROJECT);
    }
}
