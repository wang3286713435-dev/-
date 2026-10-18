package com.zhuoyu.delivery.collaboration.project.repository;

import com.zhuoyu.delivery.collaboration.project.domain.ProjectSpace;
import java.util.Optional;

public interface ProjectSpaceRepository {

    boolean insertIfAbsent(Long projectId, Long initializedBy);

    Optional<ProjectSpace> findByProjectId(Long projectId);

    Optional<ProjectSpace> findByProjectIdForUpdate(Long projectId);
}
