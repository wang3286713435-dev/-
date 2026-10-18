package com.zhuoyu.delivery.datasteward.stagedupload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository;
import com.zhuoyu.delivery.datasteward.nas.repository.LogicalDirectoryRepository.LogicalDirectoryRecord;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ResumableUploadDirectoryResolverTest {

    private final LogicalDirectoryRepository directories = mock(LogicalDirectoryRepository.class);
    private final ResumableUploadDirectoryResolver resolver = new ResumableUploadDirectoryResolver(directories);

    @Test
    void usesProjectedLegacyDirectoriesAsObjectUploadMountPoints() {
        when(directories.findById(503L, 10L)).thenReturn(Optional.of(directory(
            10L, null, "", true, "LEGACY_NAS"
        )));
        when(directories.findActiveByPath(503L, "图纸")).thenReturn(Optional.of(directory(
            11L, 10L, "图纸", false, "LEGACY_NAS"
        )));

        LogicalDirectoryRecord result = resolver.resolveTargetDirectory(
            503L, 10L, "图纸/平面图.pdf", "平面图.pdf", 7L
        );

        assertThat(result.id()).isEqualTo(11L);
    }

    @Test
    void createsOnlyLogicalLedgerDirectoriesForNestedBrowserFolderEntries() {
        when(directories.findById(503L, 10L)).thenReturn(Optional.of(directory(10L, null, "", true)));
        when(directories.findActiveByPath(503L, "图纸")).thenReturn(Optional.empty());
        when(directories.insertDirectory(503L, 10L, "图纸", "图纸", "", 0, "LOGICAL_OBJECT", false, 7L))
            .thenReturn(11L);
        when(directories.findById(503L, 11L)).thenReturn(Optional.of(directory(11L, 10L, "图纸", false)));
        when(directories.findActiveByPath(503L, "图纸/结构")).thenReturn(Optional.empty());
        when(directories.insertDirectory(503L, 11L, "图纸/结构", "结构", "图纸", 0, "LOGICAL_OBJECT", false, 7L))
            .thenReturn(12L);
        when(directories.findById(503L, 12L)).thenReturn(Optional.of(directory(12L, 11L, "图纸/结构", false)));

        LogicalDirectoryRecord result = resolver.resolveTargetDirectory(
            503L, 10L, "图纸/结构/平面图.pdf", "平面图.pdf", 7L
        );

        assertThat(result.id()).isEqualTo(12L);
        verify(directories).insertDirectory(503L, 10L, "图纸", "图纸", "", 0, "LOGICAL_OBJECT", false, 7L);
        verify(directories).insertDirectory(503L, 11L, "图纸/结构", "结构", "图纸", 0, "LOGICAL_OBJECT", false, 7L);
    }

    @Test
    void rejectsExistingFolderWhoseParentDoesNotMatchTheRequestedFolderTree() {
        when(directories.findById(503L, 10L)).thenReturn(Optional.of(directory(10L, null, "", true)));
        when(directories.findActiveByPath(503L, "图纸")).thenReturn(Optional.of(directory(11L, 99L, "图纸", false)));

        assertThatThrownBy(() -> resolver.resolveTargetDirectory(503L, 10L, "图纸/平面图.pdf", "平面图.pdf", 7L))
            .isInstanceOf(BusinessException.class)
            .extracting(error -> ((BusinessException) error).getCode())
            .isEqualTo("UPLOAD_DIRECTORY_INVALID");
    }

    @Test
    void rejectsFilePathThatDoesNotEndWithTheDeclaredFileName() {
        when(directories.findById(503L, 10L)).thenReturn(Optional.of(directory(10L, null, "", true)));

        assertThatThrownBy(() -> resolver.resolveTargetDirectory(503L, 10L, "图纸/平面图.pdf", "结构图.pdf", 7L))
            .isInstanceOf(BusinessException.class)
            .extracting(error -> ((BusinessException) error).getCode())
            .isEqualTo("UPLOAD_RELATIVE_PATH_INVALID");
    }

    private static LogicalDirectoryRecord directory(Long id, Long parentId, String path, boolean root) {
        return directory(id, parentId, path, root, "LOGICAL_OBJECT");
    }

    private static LogicalDirectoryRecord directory(
        Long id,
        Long parentId,
        String path,
        boolean root,
        String directoryMode
    ) {
        return new LogicalDirectoryRecord(id, 503L, parentId, path, path.isBlank() ? "项目根目录" : path,
            parentId == null ? null : "", 0, directoryMode, root, "ACTIVE");
    }
}
