package com.zhuoyu.delivery.collaboration.membership.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.EnumSet;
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
}
