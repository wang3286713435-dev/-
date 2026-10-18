package com.zhuoyu.delivery.core.organization.controller;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

class OrganizationAuthorizationControllerContractTest {

    @Test
    void organizationAuthorizationIsExposedUnderTheCoreManagementBoundary() throws Exception {
        RequestMapping root = OrganizationAuthorizationController.class
            .getAnnotation(RequestMapping.class);
        Method list = OrganizationAuthorizationController.class.getMethod("list");
        GetMapping mapping = list.getAnnotation(GetMapping.class);

        assertThat(root.value()).containsExactly("/api/core");
        assertThat(mapping.value()).containsExactly("/organization-units/authorization");
    }
}
