package com.zhuoyu.delivery.mobile.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.collaboration.file.UnifiedFileQueryGateway;
import com.zhuoyu.delivery.core.auth.domain.AuthenticatedPrincipal;
import com.zhuoyu.delivery.mobile.security.MobilePrincipalAccessor.CurrentMobileSession;
import com.zhuoyu.delivery.mobile.security.MobileSessionIdentity;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import com.zhuoyu.delivery.shared.contract.file.FileSearchScope;
import com.zhuoyu.delivery.shared.contract.file.UnifiedFileDtos;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class MobileUnifiedFileQueryServiceTest {

    @Test
    void returnsTheAuthoritativeRootPageWithoutChangingOpaqueIdsOrCursor() {
        MobileUnifiedFileAccessGuard guard = mock(MobileUnifiedFileAccessGuard.class);
        UnifiedFileQueryGateway gateway = mock(UnifiedFileQueryGateway.class);
        var service = new MobileUnifiedFileQueryService(guard, gateway);
        var current = current();
        var page = new UnifiedFileDtos.BrowserPage(
            "503",
            "ldh_root_opaque",
            directoryAccess("503", "ldh_root_opaque"),
            FileDirectoryIdentityMode.LEGACY_HYBRID,
            List.of(new UnifiedFileDtos.Breadcrumb("ldh_root_opaque", "项目根目录")),
            List.of(),
            "opaque_cursor_2",
            true,
            300L
        );
        when(guard.require(current, 503L, FileAction.VIEW))
            .thenReturn(new MobileUnifiedFileAccessGuard.AccessContext(42L, 503L, 8L, 2L));
        when(gateway.root(503L, 50, "opaque_cursor_1")).thenReturn(page);

        var result = service.root(current, 503L, 50, "opaque_cursor_1");

        assertThat(result).isSameAs(page);
        assertThat(result.directoryId()).isEqualTo("ldh_root_opaque");
        assertThat(result.nextCursor()).isEqualTo("opaque_cursor_2");
        verify(guard).require(current, 503L, FileAction.VIEW);
    }

    @Test
    void forwardsOpaqueDirectoryAndSearchCursorsWithoutClientSidePaging() {
        MobileUnifiedFileAccessGuard guard = mock(MobileUnifiedFileAccessGuard.class);
        UnifiedFileQueryGateway gateway = mock(UnifiedFileQueryGateway.class);
        var service = new MobileUnifiedFileQueryService(guard, gateway);
        var current = current();
        var context = new MobileUnifiedFileAccessGuard.AccessContext(42L, 503L, 8L, 2L);
        var directoryPage = page("ldh_dir_opaque", "opaque_cursor_2");
        var searchPage = page("ldh_dir_opaque", "opaque_cursor_3");
        when(guard.require(current, 503L, FileAction.VIEW)).thenReturn(context);
        when(gateway.entries(503L, "ldh_dir_opaque", 100, "opaque_cursor_1"))
            .thenReturn(directoryPage);
        when(gateway.search(
            503L,
            "施工图",
            FileSearchScope.DESCENDANTS,
            "ldh_dir_opaque",
            20,
            "opaque_cursor_2"
        )).thenReturn(searchPage);

        var entries = service.entries(
            current,
            503L,
            "ldh_dir_opaque",
            500,
            "opaque_cursor_1"
        );
        var search = service.search(
            current,
            503L,
            " 施工图 ",
            FileSearchScope.DESCENDANTS,
            "ldh_dir_opaque",
            20,
            "opaque_cursor_2"
        );

        assertThat(entries).isSameAs(directoryPage);
        assertThat(search).isSameAs(searchPage);
        assertThat(entries.items().getFirst().access().contentSafety().scanState()).isEqualTo(UnifiedFileDtos.ScanState.NOT_SCANNED);
        assertThat(search.items().getFirst().access().allowedActions()).contains(FileAction.PREVIEW,FileAction.DOWNLOAD).doesNotContain(FileAction.SHARE);
        assertThat(search.nextCursor()).isEqualTo("opaque_cursor_3");
    }

    @Test
    void rejectsScopedSearchWithoutAnOpaqueDirectoryHandle() {
        MobileUnifiedFileAccessGuard guard = mock(MobileUnifiedFileAccessGuard.class);
        UnifiedFileQueryGateway gateway = mock(UnifiedFileQueryGateway.class);
        var service = new MobileUnifiedFileQueryService(guard, gateway);
        var current = current();
        when(guard.require(current, 503L, FileAction.VIEW))
            .thenReturn(new MobileUnifiedFileAccessGuard.AccessContext(42L, 503L, 8L, 2L));

        assertThatThrownBy(() -> service.search(
            current,
            503L,
            "施工图",
            FileSearchScope.CURRENT_DIRECTORY,
            null,
            50,
            null
        )).isInstanceOfSatisfying(BusinessException.class, exception ->
            assertThat(exception.getCode()).isEqualTo("FILE_ACCESS_CONTEXT_INVALID"));
    }

    @Test
    void returnsDetailOnlyWhenTheOpaqueFileAndProjectStillMatch() {
        MobileUnifiedFileAccessGuard guard = mock(MobileUnifiedFileAccessGuard.class);
        UnifiedFileQueryGateway gateway = mock(UnifiedFileQueryGateway.class);
        var service = new MobileUnifiedFileQueryService(guard, gateway);
        var current = current();
        var context = new MobileUnifiedFileAccessGuard.AccessContext(42L, 503L, 8L, 2L);
        var detail = detail("503", "lfh_file_opaque");
        when(guard.require(current, 503L, FileAction.VIEW)).thenReturn(context);
        when(gateway.detail(503L, "lfh_file_opaque")).thenReturn(detail);

        assertThat(service.detail(current, 503L, "lfh_file_opaque")).isSameAs(detail);
        assertThat(detail.access().contentSafety().scanState()).isEqualTo(UnifiedFileDtos.ScanState.NOT_SCANNED);

        when(gateway.detail(503L, "lfh_file_opaque"))
            .thenReturn(detail("504", "lfh_file_opaque"));
        assertThatThrownBy(() -> service.detail(current, 503L, "lfh_file_opaque"))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("FILE_RESOURCE_NOT_FOUND"));
    }

    @Test
    void rejectsAResponseWhoseNestedResourceEscapesTheCurrentProject() {
        MobileUnifiedFileAccessGuard guard = mock(MobileUnifiedFileAccessGuard.class);
        UnifiedFileQueryGateway gateway = mock(UnifiedFileQueryGateway.class);
        var service = new MobileUnifiedFileQueryService(guard, gateway);
        var current = current();
        when(guard.require(current, 503L, FileAction.VIEW))
            .thenReturn(new MobileUnifiedFileAccessGuard.AccessContext(42L, 503L, 8L, 2L));
        when(gateway.root(503L, 50, null)).thenReturn(new UnifiedFileDtos.BrowserPage(
            "503",
            "ldh_root_opaque",
            directoryAccess("503", "ldh_root_opaque"),
            FileDirectoryIdentityMode.LEGACY_HYBRID,
            List.of(),
            List.of(entry("504", "lfh_other_project")),
            null,
            false,
            1L
        ));

        assertThatThrownBy(() -> service.root(current, 503L, 50, null))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("FILE_RESOURCE_NOT_FOUND"));
    }

    @Test
    void rejectsCurrentDirectoryAccessThatEscapesTheProjectOrPageIdentity() {
        MobileUnifiedFileAccessGuard guard = mock(MobileUnifiedFileAccessGuard.class);
        UnifiedFileQueryGateway gateway = mock(UnifiedFileQueryGateway.class);
        var service = new MobileUnifiedFileQueryService(guard, gateway);
        var current = current();
        when(guard.require(current, 503L, FileAction.VIEW))
            .thenReturn(new MobileUnifiedFileAccessGuard.AccessContext(42L, 503L, 8L, 2L));
        var page = page("ldh_root_opaque", null);
        when(gateway.root(503L, 50, null)).thenReturn(new UnifiedFileDtos.BrowserPage(
            page.projectId(),
            page.directoryId(),
            directoryAccess("504", "ldh_other"),
            page.identityMode(), page.breadcrumbs(), page.items(), page.nextCursor(),
            page.hasMore(), page.total()
        ));

        assertThatThrownBy(() -> service.root(current, 503L, 50, null))
            .isInstanceOfSatisfying(BusinessException.class, exception ->
                assertThat(exception.getCode()).isEqualTo("FILE_RESOURCE_NOT_FOUND"));
    }

    @Test
    void projectSearchUsesTheProjectRootContextInsteadOfClientDirectory() {
        MobileUnifiedFileAccessGuard guard = mock(MobileUnifiedFileAccessGuard.class);
        UnifiedFileQueryGateway gateway = mock(UnifiedFileQueryGateway.class);
        var service = new MobileUnifiedFileQueryService(guard, gateway);
        var current = current();
        var rootPage = page("ldh_root_opaque", null);
        when(guard.require(current, 503L, FileAction.VIEW))
            .thenReturn(new MobileUnifiedFileAccessGuard.AccessContext(42L, 503L, 8L, 2L));
        when(gateway.search(
            503L, "施工图", FileSearchScope.PROJECT, null, 50, null
        )).thenReturn(rootPage);

        assertThat(service.search(
            current, 503L, "施工图", FileSearchScope.PROJECT, "ldh_client", 50, null
        )).isSameAs(rootPage);
        verify(gateway).search(
            503L, "施工图", FileSearchScope.PROJECT, null, 50, null
        );
    }

    private UnifiedFileDtos.BrowserPage page(String directoryId, String nextCursor) {
        return new UnifiedFileDtos.BrowserPage(
            "503",
            directoryId,
            directoryAccess("503", directoryId),
            FileDirectoryIdentityMode.LEGACY_HYBRID,
            List.of(new UnifiedFileDtos.Breadcrumb(directoryId, "当前目录")),
            List.of(entry("503", "lfh_file_opaque")),
            nextCursor,
            nextCursor != null,
            300L
        );
    }

    private UnifiedFileDtos.BrowserEntry entry(String projectId, String fileId) {
        return new UnifiedFileDtos.BrowserEntry(
            new UnifiedFileDtos.ResourceAccess(
                projectId,
                new UnifiedFileDtos.ResourceIdentity(
                    null,
                    "ldh_dir_opaque",
                    fileId,
                    "rvh_revision_opaque",
                    null,
                    null,
                    null,
                    null
                ),
                "FILE",
                "ACTIVE",
                "OBJECT_STORED",
                com.zhuoyu.delivery.shared.contract.file.FileAvailabilityReason.AVAILABLE,
                Set.of(FileAction.VIEW,FileAction.PREVIEW,FileAction.DOWNLOAD,FileAction.SHARE),
                1L,
                new UnifiedFileDtos.ContentSafety(UnifiedFileDtos.IntegrityState.VERIFIED,UnifiedFileDtos.ScanState.NOT_SCANNED,null)
            ),
            "施工图.pdf",
            "pdf",
            "application/pdf",
            1024L,
            2,
            "2026-07-24T00:00:00Z",
            false,
            "项目根目录/施工图.pdf"
        );
    }

    private UnifiedFileDtos.ResourceAccess directoryAccess(
        String projectId,
        String directoryId
    ) {
        return new UnifiedFileDtos.ResourceAccess(
            projectId,
            new UnifiedFileDtos.ResourceIdentity(
                directoryId, null, null, null, null, null, null, null
            ),
            "DIRECTORY",
            "ACTIVE",
            "NOT_APPLICABLE",
            Set.of(FileAction.VIEW),
            7L
        );
    }

    private UnifiedFileDtos.FileDetail detail(String projectId, String fileId) {
        return new UnifiedFileDtos.FileDetail(
            entry(projectId, fileId).access(),
            "施工图.pdf",
            "pdf",
            "application/pdf",
            "DOCUMENT",
            1024L,
            2,
            "V2",
            "ARCH",
            "DRAWING",
            "2026-07-23T00:00:00Z",
            "2026-07-24T00:00:00Z",
            "创建人",
            "修改人",
            "项目根目录/施工图.pdf",
            "AVAILABLE",
            "NOT_APPLICABLE"
        );
    }

    private CurrentMobileSession current() {
        return new CurrentMobileSession(
            new AuthenticatedPrincipal(42L, "employee", 503L),
            new MobileSessionIdentity(9L, "wx-device-1")
        );
    }
}
