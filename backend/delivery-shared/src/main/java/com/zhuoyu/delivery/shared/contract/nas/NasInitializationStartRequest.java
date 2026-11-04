package com.zhuoyu.delivery.shared.contract.nas;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

public record NasInitializationStartRequest(
    @NotNull @PositiveOrZero Long expectedCandidateRowVersion,
    @NotNull @PositiveOrZero Long expectedRootRowVersion,
    @NotNull NasInitializationMode mode,
    @NotNull Boolean createProject,
    @Positive Long projectManagerUserId,
    NasProjectCreationKind creationKind,
    @Valid NasProjectAttributes projectAttributes
) {
    public NasInitializationStartRequest(Long expectedCandidateRowVersion, Long expectedRootRowVersion,
        NasInitializationMode mode, Boolean createProject, Long projectManagerUserId) {
        this(expectedCandidateRowVersion, expectedRootRowVersion, mode, createProject, projectManagerUserId, null, null);
    }

    public NasProjectCreationKind effectiveCreationKind() {
        return creationKind == null ? NasProjectCreationKind.EXISTING_FOLDER : creationKind;
    }

    @JsonIgnore
    @AssertTrue(message = "项目创建选项只能用于新增项目")
    public boolean isCreationOptionsValid() {
        return creationKind == null && projectAttributes == null
            || Boolean.TRUE.equals(createProject) && mode == NasInitializationMode.INITIALIZE;
    }
}
