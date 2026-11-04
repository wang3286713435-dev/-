package com.zhuoyu.delivery.datasteward.filetask;

/** Optional conversion adapter. The existing queue continues to own leases/cancellation/recovery. */
public interface OfficePreviewTaskPort {
    FileTaskItemOutcome convert(FileTaskExecutionControl control, FileTaskStore.TaskItemSnapshot item);
}
