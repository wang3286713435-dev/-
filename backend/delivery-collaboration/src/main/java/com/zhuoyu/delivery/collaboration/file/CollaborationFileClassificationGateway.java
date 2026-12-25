package com.zhuoyu.delivery.collaboration.file;

import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.BatchFileClassificationRequest;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.BatchFileClassificationResult;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.ClassificationSnapshot;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.CreatePresetDisciplineDirectoriesRequest;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.CreatePresetDisciplineDirectoriesResult;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.DirectoryClassificationItem;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.DisciplineOption;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.FileClassificationItem;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.UpdateDirectoryDisciplineRequest;
import com.zhuoyu.delivery.collaboration.file.CollaborationFileClassificationDtos.UpdateFileClassificationRequest;
import java.util.List;

public interface CollaborationFileClassificationGateway {

    List<DisciplineOption> listDisciplines(long projectId);

    ClassificationSnapshot readClassifications(
        long projectId,
        List<String> fileIds,
        List<String> directoryIds
    );

    List<String> filterFileIdsByDiscipline(
        long projectId,
        String disciplineCode
    );

    FileClassificationItem updateFileClassification(
        long userId,
        long projectId,
        String fileId,
        UpdateFileClassificationRequest request
    );

    BatchFileClassificationResult batchUpdateFileClassification(
        long userId,
        long projectId,
        BatchFileClassificationRequest request
    );

    DirectoryClassificationItem updateDirectoryDefaultDiscipline(
        long userId,
        long projectId,
        String directoryId,
        UpdateDirectoryDisciplineRequest request
    );

    CreatePresetDisciplineDirectoriesResult createPresetDisciplineDirectories(
        long userId,
        long projectId,
        CreatePresetDisciplineDirectoriesRequest request
    );
}
