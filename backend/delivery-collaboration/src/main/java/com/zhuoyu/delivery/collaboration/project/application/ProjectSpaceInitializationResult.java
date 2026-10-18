package com.zhuoyu.delivery.collaboration.project.application;

import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;

public record ProjectSpaceInitializationResult(
    ProjectSpace projectSpace,
    boolean created,
    int importedMemberCount
) {
}
