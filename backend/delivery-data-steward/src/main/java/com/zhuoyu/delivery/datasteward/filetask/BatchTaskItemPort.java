package com.zhuoyu.delivery.datasteward.filetask;

@FunctionalInterface
public interface BatchTaskItemPort {

    FileTaskItemOutcome execute(
        FileTaskExecutionControl control,
        FileTaskStore.TaskItemSnapshot item
    );
}
