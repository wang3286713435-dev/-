package com.zhuoyu.delivery.collaboration.file;

import java.util.List;

public final class CollaborationFileClassificationDtos {

    private CollaborationFileClassificationDtos() {
    }

    public record DisciplineOption(
        String code,
        String name,
        String scope,
        int sortOrder
    ) {
    }

    public record FileClassificationItem(
        String fileId,
        String disciplineCode,
        String disciplineName,
        String storeyLabel
    ) {
    }

    public record DirectoryClassificationItem(
        String directoryId,
        String defaultDisciplineCode,
        String defaultDisciplineName
    ) {
    }

    public record ClassificationSnapshot(
        List<FileClassificationItem> files,
        List<DirectoryClassificationItem> directories
    ) {
    }

    public record UpdateFileClassificationRequest(
        String disciplineCode,
        String storeyLabel
    ) {
    }

    public record BatchFileClassificationRequest(
        List<String> fileIds,
        String disciplineCode,
        String storeyLabel,
        Boolean updateStorey
    ) {
    }

    public record BatchFileClassificationResult(
        int updatedCount,
        String disciplineCode,
        String disciplineName,
        String storeyLabel
    ) {
    }

    public record UpdateDirectoryDisciplineRequest(
        String disciplineCode
    ) {
    }

    public record CreatePresetDisciplineDirectoriesRequest(
        String parentDirectoryId,
        List<String> disciplineCodes
    ) {
    }

    public record CreatePresetDisciplineDirectoriesResult(
        List<String> createdDirectoryNames,
        List<String> existingDirectoryNames
    ) {
    }
}
