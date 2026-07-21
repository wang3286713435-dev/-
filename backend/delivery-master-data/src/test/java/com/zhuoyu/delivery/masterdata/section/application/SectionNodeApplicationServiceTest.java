package com.zhuoyu.delivery.masterdata.section.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.audit.application.AuditLogApplicationService;
import com.zhuoyu.delivery.masterdata.section.domain.SectionNode;
import com.zhuoyu.delivery.masterdata.section.repository.SectionNodeRepository;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class SectionNodeApplicationServiceTest {

    private static final Long PROJECT_ID = 503L;

    private SectionNodeRepository repository;
    private SectionNodeApplicationService service;

    @BeforeEach
    void setUp() {
        repository = mock(SectionNodeRepository.class);
        service = new SectionNodeApplicationService(repository, mock(AuditLogApplicationService.class));
    }

    @Test
    void selectableTreeOnlyContainsSameProjectActiveNonRootNodes() {
        when(repository.findByProject(PROJECT_ID)).thenReturn(List.of(
            node(1L, PROJECT_ID, null, "ROOT", "工程根节点", 1, "/1", "ACTIVE"),
            node(10L, PROJECT_ID, 1L, "B2", "B2", 2, "/1/10", "ACTIVE"),
            node(11L, PROJECT_ID, 10L, "STRUCTURE", "结构", 3, "/1/10/11", "ACTIVE"),
            node(12L, PROJECT_ID, 10L, "MEP", "机电", 3, "/1/10/12", "DISABLED"),
            node(13L, 504L, null, "OTHER", "其他项目", 1, "/13", "ACTIVE")
        ));

        var result = service.selectableTree(PROJECT_ID);

        assertThat(result).hasSize(1);
        assertThat(result.getFirst())
            .extracting("id", "projectId", "parentId", "code")
            .containsExactly(10L, PROJECT_ID, null, "B2");
        assertThat(result.getFirst().children())
            .extracting("id", "projectId", "parentId", "code")
            .containsExactly(tuple(11L, PROJECT_ID, 10L, "STRUCTURE"));
    }

    @Test
    void selectableTreeIsEmptyWhenProjectOnlyHasAutomaticRoot() {
        when(repository.findByProject(PROJECT_ID)).thenReturn(List.of(
            node(1L, PROJECT_ID, null, "ROOT", "工程根节点", 1, "/1", "ACTIVE")
        ));

        assertThat(service.selectableTree(PROJECT_ID)).isEmpty();
    }

    @Test
    void activeBusinessNodeCanBeUsedForANewBinding() {
        SectionNode node = node(10L, PROJECT_ID, 1L, "B2", "B2", 2, "/1/10", "ACTIVE");
        when(repository.findByProjectAndIdForUpdate(PROJECT_ID, 10L)).thenReturn(Optional.of(node));

        assertThat(service.requireSelectableForBinding(PROJECT_ID, 10L)).isSameAs(node);
        verify(repository).findByProjectAndIdForUpdate(PROJECT_ID, 10L);
    }

    @Test
    void disabledNodeIsRejectedForANewBinding() {
        SectionNode node = node(10L, PROJECT_ID, 1L, "B2", "B2", 2, "/1/10", "DISABLED");
        when(repository.findByProjectAndIdForUpdate(PROJECT_ID, 10L)).thenReturn(Optional.of(node));

        assertThatThrownBy(() -> service.requireSelectableForBinding(PROJECT_ID, 10L))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("MASTERDATA_SECTION_NODE_NOT_BINDABLE");
    }

    @Test
    void automaticRootIsRejectedForANewBinding() {
        SectionNode root = node(1L, PROJECT_ID, null, "ROOT", "工程根节点", 1, "/1", "ACTIVE");
        when(repository.findByProjectAndIdForUpdate(PROJECT_ID, 1L)).thenReturn(Optional.of(root));

        assertThatThrownBy(() -> service.requireSelectableForBinding(PROJECT_ID, 1L))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("MASTERDATA_SECTION_NODE_NOT_BINDABLE");
    }

    @Test
    void crossProjectNodeIsRejectedForANewBinding() {
        SectionNode otherProjectNode = node(99L, 504L, null, "B2", "B2", 1, "/99", "ACTIVE");
        when(repository.findByProjectAndIdForUpdate(PROJECT_ID, 99L)).thenReturn(Optional.of(otherProjectNode));

        assertThatThrownBy(() -> service.requireSelectableForBinding(PROJECT_ID, 99L))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("MASTERDATA_SECTION_NODE_NOT_FOUND");
        verify(repository).findByProjectAndIdForUpdate(PROJECT_ID, 99L);
    }

    @Test
    void softDeletedNodeIsRejectedForANewBinding() {
        when(repository.findByProjectAndIdForUpdate(PROJECT_ID, 10L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.requireSelectableForBinding(PROJECT_ID, 10L))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("MASTERDATA_SECTION_NODE_NOT_FOUND");
    }

    @Test
    void deletionLocksTheWholeSubtreeBeforeCheckingModelBindings() {
        SectionNode node = node(10L, PROJECT_ID, 1L, "B2", "B2", 2, "/1/10", "ACTIVE");
        when(repository.findByProjectAndIdForUpdate(PROJECT_ID, 10L)).thenReturn(Optional.of(node));

        service.delete(7L, PROJECT_ID, 10L);

        InOrder order = inOrder(repository);
        order.verify(repository).findByProjectAndIdForUpdate(PROJECT_ID, 10L);
        order.verify(repository).lockSubtreeForUpdate(PROJECT_ID, "/1/10");
        order.verify(repository).hasModelBindingInSubtree(PROJECT_ID, "/1/10");
        order.verify(repository).markDeletedByPath(PROJECT_ID, "/1/10", 7L);
    }

    @Test
    void ancestorSubtreeContainingAModelBindingCannotBeDeleted() {
        SectionNode node = node(10L, PROJECT_ID, 1L, "B2", "B2", 2, "/1/10", "ACTIVE");
        when(repository.findByProjectAndIdForUpdate(PROJECT_ID, 10L)).thenReturn(Optional.of(node));
        when(repository.hasModelBindingInSubtree(PROJECT_ID, "/1/10")).thenReturn(true);

        assertThatThrownBy(() -> service.delete(7L, PROJECT_ID, 10L))
            .isInstanceOf(BusinessException.class)
            .extracting("code")
            .isEqualTo("MASTERDATA_SECTION_SUBTREE_MODEL_BOUND");
        verify(repository, never()).markDeletedByPath(PROJECT_ID, "/1/10", 7L);
    }

    private static SectionNode node(
        Long id,
        Long projectId,
        Long parentId,
        String code,
        String name,
        int level,
        String path,
        String status
    ) {
        return new SectionNode(id, projectId, parentId, code, name, level, path, 0, status);
    }
}
