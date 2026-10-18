package com.zhuoyu.delivery.datasteward.filetask;

@FunctionalInterface
public interface DirectoryCopyTaskPort {

    FileTaskItemOutcome copy(
        FileTaskExecutionControl control,
        FileTaskStore.TaskItemSnapshot item
    );
}
