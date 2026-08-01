package com.zhuoyu.delivery.core.user.controller;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.core.user.dto.AuthorizationChangeCommitRequest;
import com.zhuoyu.delivery.core.user.dto.AuthorizationChangePreviewRequest;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;

class AuthorizationChangeControllerContractTest {

    @Test
    void exposesTheFrozenPreviewAndCommitRoutes() throws Exception {
        RequestMapping root = AuthorizationChangeController.class.getAnnotation(RequestMapping.class);
        assertThat(root.value()).containsExactly("/api/core");

        PostMapping preview = AuthorizationChangeController.class
            .getDeclaredMethod("preview", AuthorizationChangePreviewRequest.class)
            .getAnnotation(PostMapping.class);
        PostMapping commit = AuthorizationChangeController.class
            .getDeclaredMethod("commit", AuthorizationChangeCommitRequest.class)
            .getAnnotation(PostMapping.class);

        assertThat(preview.value()).containsExactly("/authorization-changes:preview");
        assertThat(commit.value()).containsExactly("/authorization-changes:commit");
    }
}
