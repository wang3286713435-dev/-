package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpStatus;

final class StorageRelocationAmbiguityPolicy {

    private StorageRelocationAmbiguityPolicy() {
    }

    static void validateSelection(
        Long projectId,
        FileEvidence source,
        FileEvidence candidate,
        List<Long> frozenCandidateFileIds
    ) {
        if (candidate == null || frozenCandidateFileIds == null
            || !frozenCandidateFileIds.contains(candidate.fileId())) {
            throw new BusinessException(
                "STORAGE_RELOCATION_CANDIDATE_NOT_ALLOWED",
                "所选文件不在本次巡检冻结的候选范围内，请刷新后重试。",
                HttpStatus.CONFLICT
            );
        }
        if (projectId == null || source == null
            || !projectId.equals(source.projectId())
            || !projectId.equals(candidate.projectId())
            || candidate.deleted()
            || !"SOURCE_ACTIVE".equals(candidate.sourceState())) {
            throw new BusinessException(
                "STORAGE_RELOCATION_CANDIDATE_INVALID",
                "所选文件已失效或不属于当前项目，请刷新后重试。",
                HttpStatus.CONFLICT
            );
        }
        boolean sameName = normalizedName(source.fileName()).equals(normalizedName(candidate.fileName()));
        boolean sameSize = source.sizeBytes() == candidate.sizeBytes();
        boolean checksumCompatible = blank(source.checksum())
            || blank(candidate.checksum())
            || source.checksum().trim().equalsIgnoreCase(candidate.checksum().trim());
        if (!sameName || !sameSize || !checksumCompatible) {
            throw new BusinessException(
                "STORAGE_RELOCATION_EVIDENCE_MISMATCH",
                "所选文件与原台账证据不一致，请重新确认。",
                HttpStatus.CONFLICT
            );
        }
    }

    private static String normalizedName(String value) {
        if (value == null) {
            return "";
        }
        return Normalizer.normalize(value.trim(), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    record FileEvidence(
        Long fileId,
        Long projectId,
        String fileName,
        long sizeBytes,
        String checksum,
        String sourceState,
        boolean deleted
    ) {
    }
}
