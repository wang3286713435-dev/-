package com.zhuoyu.delivery.collaboration.membership.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ProjectUnitTest {

    @Test
    void exposesOnlyFrozenV1UnitTypes() {
        assertThat(ProjectUnit.Type.values()).containsExactly(
            ProjectUnit.Type.OWNER,
            ProjectUnit.Type.CONSULTING,
            ProjectUnit.Type.DESIGN,
            ProjectUnit.Type.SUPERVISION,
            ProjectUnit.Type.CONSTRUCTION,
            ProjectUnit.Type.OTHER
        );
    }
}
