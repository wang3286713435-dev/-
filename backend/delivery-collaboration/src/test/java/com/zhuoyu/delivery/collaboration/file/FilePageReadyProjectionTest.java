package com.zhuoyu.delivery.collaboration.file;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.collaboration.membership.domain.*;
import com.zhuoyu.delivery.collaboration.membership.repository.ProjectRoleRepository;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessContext;
import com.zhuoyu.delivery.collaboration.session.application.WorkspaceAccessService;
import com.zhuoyu.delivery.shared.contract.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class FilePageReadyProjectionTest {
    private static final Long PROJECT = 971L;
    private static final String TOKEN = "test-workspace";
    private static final ProjectPermission FILE = new ProjectPermission("FILE", "VIEW", DataScope.PROJECT);
    private static final ProjectPermission BIM = new ProjectPermission("BIM", "VIEW", DataScope.PROJECT);
    private final WorkspaceAccessService workspaces = mock(WorkspaceAccessService.class);
    private final ProjectRoleRepository roles = mock(ProjectRoleRepository.class);
    private final WorkspaceAccessContext actor = new WorkspaceAccessContext(2L, 3L, PROJECT, 4L,
        ProjectMembership.MemberType.INTERNAL, 1, null);
    private final ObjectMapper json = new ObjectMapper();

    static UnifiedFileDtos.BrowserEntry file(String name, String id, String version) {
        return new UnifiedFileDtos.BrowserEntry(new UnifiedFileDtos.ResourceAccess("971",
            new UnifiedFileDtos.ResourceIdentity(null, "dir", id, version, null, null, null, null),
            "FILE", "ACTIVE", "OBJECT_STORED", Set.of(FileAction.VIEW)), name, name.substring(name.lastIndexOf('.') + 1),
            null, 32L, 1, null, false, null);
    }

    static UnifiedFileDtos.BrowserPage page(UnifiedFileDtos.BrowserEntry... items) {
        var dir = new UnifiedFileDtos.ResourceAccess("971", new UnifiedFileDtos.ResourceIdentity(
            "dir", null, null, null, null, null, null, null), "DIRECTORY", "ACTIVE", "NOT_APPLICABLE", Set.of(FileAction.VIEW), 1L);
        return new UnifiedFileDtos.BrowserPage("971", "dir", dir, FileDirectoryIdentityMode.LEGACY_HYBRID,
            List.of(), List.of(items), "next", true, 52L);
    }

    @Test void directoryPageUsesOneExactBatchAndOmitsHintForEveryOtherRow() {
        var reads = new ArrayList<Map<String,String>>();
        var page = page(file("One.IfC","f1","v1"), file("Two.ifc","f2","v2"), file("readme.txt","f3","v3"));
        var gateway = mock(UnifiedFileQueryGateway.class, invocation -> switch (invocation.getMethod().getName()) {
            case "root" -> page;
            case "readyFileRevisions" -> {
                reads.add(invocation.getArgument(2)); yield Map.of("f1","v1","f2","obsolete");
            }
            default -> org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation);
        });
        when(workspaces.requireAccess(PROJECT, TOKEN, FILE)).thenReturn(actor);
        when(roles.findEffectivePermissions(PROJECT, actor.memberId())).thenReturn(List.of(FILE, BIM));
        var result = new UnifiedFileQueryService(workspaces,gateway,roles).root(PROJECT,TOKEN,20,null);
        var rows = json.valueToTree(result).get("items");
        assertThat(rows.get(0).path("bimPreviewReady").asBoolean(false)).isTrue();
        assertThat(rows.get(1).has("bimPreviewReady") || rows.get(2).has("bimPreviewReady")).isFalse();
        assertThat(reads).containsExactly(Map.of("f1","v1","f2","v2"));
        assertThat(result.nextCursor()).isEqualTo("next");
    }

    @Test void projectSearchAndChildDirectoryCarryTheSameExactHintWithoutChangingPagination() {
        var gateway = mock(UnifiedFileQueryGateway.class);
        var original = page(file("frame.ifc","f","rev"));
        when(gateway.entries(PROJECT,"dir",20,"old")).thenReturn(original);
        when(gateway.search(PROJECT,"frame",FileSearchScope.PROJECT,null,20,"old")).thenReturn(original);
        when(gateway.readyFileRevisions(PROJECT,original.identityMode(),Map.of("f","rev")))
            .thenReturn(Map.of("f","rev"));
        when(workspaces.requireAccess(PROJECT,TOKEN,FILE)).thenReturn(actor);
        when(roles.findEffectivePermissions(PROJECT,actor.memberId())).thenReturn(List.of(FILE,BIM));
        var service = new UnifiedFileQueryService(workspaces,gateway,roles);
        for (var actual : List.of(service.entries(PROJECT,TOKEN,"dir",20,"old"),
            service.search(PROJECT,TOKEN,"frame",FileSearchScope.PROJECT,null,20,"old"))) {
            assertThat(json.valueToTree(actual.items().getFirst()).path("bimPreviewReady").asBoolean(false)).isTrue();
            assertThat(actual.nextCursor()).isEqualTo(original.nextCursor());
            assertThat(actual.total()).isEqualTo(original.total());
        }
        verify(gateway, times(2)).readyFileRevisions(PROJECT,original.identityMode(),Map.of("f","rev"));
    }

    @Test void noBimPermissionStillReturnsTheRegularPageAndNoHintOrLookup() {
        var gateway = mock(UnifiedFileQueryGateway.class);
        var original = page(file("frame.ifc","f","rev"));
        when(gateway.root(PROJECT,20,null)).thenReturn(original);
        when(workspaces.requireAccess(PROJECT,TOKEN,FILE)).thenReturn(actor);
        when(roles.findEffectivePermissions(PROJECT,actor.memberId())).thenReturn(List.of(FILE));
        var result = new UnifiedFileQueryService(workspaces,gateway,roles).root(PROJECT,TOKEN,20,null);
        assertThat(json.valueToTree(result).get("items").get(0).has("bimPreviewReady")).isFalse();
        verify(gateway,never()).readyFileRevisions(any(),any(),any());
    }

    @Test void noModelWithCurrentRevisionSkipsTheExtraRead() {
        var gateway = mock(UnifiedFileQueryGateway.class);
        var original = page(file("plan.pdf","f1","r1"),file("New.ifc","f2",null));
        when(gateway.root(PROJECT,20,null)).thenReturn(original);
        when(workspaces.requireAccess(PROJECT,TOKEN,FILE)).thenReturn(actor);
        when(roles.findEffectivePermissions(PROJECT,actor.memberId())).thenReturn(List.of(FILE,BIM));
        var result = new UnifiedFileQueryService(workspaces,gateway,roles).root(PROJECT,TOKEN,20,null);
        assertThat(result.items()).hasSize(2).allMatch(e -> !json.valueToTree(e).has("bimPreviewReady"));
        verify(gateway,never()).readyFileRevisions(any(),any(),any());
    }
}
