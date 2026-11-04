package com.zhuoyu.delivery.datasteward.officepreview;

import com.zhuoyu.delivery.datasteward.filetask.FileTaskStore;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class OfficePreviewTasks {
    private OfficePreviewTasks() { }
    public static FileTaskStore.CreateTask create(OfficePreviewSource source, String engineProfile, long userId, Instant now) {
        String key = source.key(engineProfile);
        return new FileTaskStore.CreateTask(UUID.randomUUID(), source.projectId(), FileTaskStore.TaskType.OFFICE_PREVIEW,
            "office." + key, key, userId, now, null,
            List.of(new FileTaskStore.TaskItemInput(1, FileTaskStore.ResourceType.FILE, source.fileId(), null,
                source.revisionId(), source.checksum(), source.sizeBytes(), "source."+source.extension(), 0)),
            null, null, null, null);
    }
}
