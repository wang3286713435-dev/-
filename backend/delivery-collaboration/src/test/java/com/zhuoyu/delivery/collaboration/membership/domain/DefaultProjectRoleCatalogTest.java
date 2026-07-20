package com.zhuoyu.delivery.collaboration.membership.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.EnumSet;
import java.util.List;
import org.junit.jupiter.api.Test;

class DefaultProjectRoleCatalogTest {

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
    void participantGetsOnlyApprovedProjectScopedFileAndBimCapabilities() {
        assertThat(assetPermissions(SystemRoleCode.PARTICIPANT)).containsExactlyInAnyOrder(
            permission("FILE", "VIEW"),
            permission("FILE", "PREVIEW"),
            permission("FILE", "DOWNLOAD"),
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

    private List<ProjectPermission> assetPermissions(SystemRoleCode roleCode) {
        return DefaultProjectRoleCatalog.template(roleCode).permissions().stream()
            .filter(permission -> "FILE".equals(permission.moduleCode()) || "BIM".equals(permission.moduleCode()))
            .toList();
    }

    private ProjectPermission permission(String moduleCode, String actionCode) {
        return new ProjectPermission(moduleCode, actionCode, DataScope.PROJECT);
    }
}
