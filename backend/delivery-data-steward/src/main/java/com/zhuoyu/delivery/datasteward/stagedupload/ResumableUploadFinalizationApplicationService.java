package com.zhuoyu.delivery.datasteward.stagedupload;

import com.zhuoyu.delivery.core.project.application.ProjectAccessApplicationService;
import com.zhuoyu.delivery.core.rbac.application.AuthorizationGateway;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner.Decision;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner.ScanResult;
import com.zhuoyu.delivery.shared.contract.file.FileAction;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.io.IOException;
import java.io.InputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class ResumableUploadFinalizationApplicationService {

    private static final Logger LOG = LoggerFactory.getLogger(ResumableUploadFinalizationApplicationService.class);

    private final ProjectAccessApplicationService projectAccess;
    private final AuthorizationGateway authorization;
    private final ResumableUploadSessionRepository repository;
    private final StorageService storage;
    private final ResumableUploadContentSafetyScanner scanner;
    private final ResumableUploadLedgerCommitService commits;
    private final Clock clock;
    private TemporaryModelUploadPolicy temporaryModelUploads;
    private boolean allowOversizedVerifiedIfc = true;
    private long clamavStreamMaxBytes = 100L * 1024L * 1024L;

    @org.springframework.beans.factory.annotation.Autowired
    public void setTemporaryModelUploads(TemporaryModelUploadPolicy policy) { temporaryModelUploads = policy; }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAllowOversizedVerifiedIfc(
        @Value("${delivery.mobile.upload.allow-oversized-verified-ifc:true}") boolean allowOversizedVerifiedIfc
    ) {
        this.allowOversizedVerifiedIfc = allowOversizedVerifiedIfc;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setClamavStreamMaxBytes(
        @Value("${delivery.mobile.upload.clamav-stream-max-bytes:104857600}") long clamavStreamMaxBytes
    ) {
        this.clamavStreamMaxBytes = clamavStreamMaxBytes;
    }

    public ResumableUploadFinalizationApplicationService(
        ProjectAccessApplicationService projectAccess,
        AuthorizationGateway authorization,
        ResumableUploadSessionRepository repository,
        StorageService storage,
        ResumableUploadContentSafetyScanner scanner,
        ResumableUploadLedgerCommitService commits,
        Clock clock
    ) {
        this.projectAccess = projectAccess;
        this.authorization = authorization;
        this.repository = repository;
        this.storage = storage;
        this.scanner = scanner;
        this.commits = commits;
        this.clock = clock;
    }

    public VerificationResult verify(FinalizeCommand command) {
        requireCommand(command);
        projectAccess.requireAccessibleProject(command.userId(), command.projectId());
        authorization.requireAllowed(
            command.userId(), command.projectId(), FileAction.UPLOAD.permissionCode(), "PROJECT"
        );
        Instant now = clock.instant();
        ResumableUploadSessionRepository.FinalizationClaim claim = repository.claimForVerification(
            command.projectId(), command.userId(), command.sessionId(), command.entryId(), now
        );
        boolean temporary = temporaryModelUploads != null && temporaryModelUploads.isTemporary(command.projectId());
        boolean ordinaryIfc = !temporary && "ifc".equals(TemporaryModelUploadPolicy.extension(claim.target().originalName()));
        StorageService.ObjectWriteResult object;
        try {
            object = storage.composeResumableUploadObject(
                claim.parts(), claim.target().originalName(),
                ordinaryIfc ? "application/ifc" : claim.target().declaredContentType(),
                claim.target().declaredSizeBytes(), claim.target().declaredChecksum()
            );
        } catch (RuntimeException exception) {
            repository.markRetrying(claim);
            throw exception;
        }
        ResumableUploadSessionRepository.ComposedObjectReceipt receipt;
        try {
            receipt = repository.recordComposedObject(claim, object, now);
        } catch (RuntimeException exception) {
            storage.removeUncommittedUploadObject(object);
            repository.markRetrying(claim);
            throw exception;
        }
        String detectedContentType = null;
        if (temporary
            && TemporaryModelUploadPolicy.isModelName(claim.target().originalName())) {
            try (InputStream input = storage.openResumableUploadObject(object)) {
                detectedContentType = TemporaryModelUploadPolicy.inspect(claim.target().originalName(), input,
                    claim.target().declaredSizeBytes());
            } catch (BusinessException rejected) {
                repository.markScanRejected(claim, receipt.storageObjectId(), rejected.getCode(), rejected.getMessage(), now);
                throw rejected;
            } catch (IOException unavailable) {
                return new VerificationResult(receipt.storageObjectId(), receipt.state());
            }
        }
        ScanResult scan;
        boolean verifiedTempIfc = temporary && "application/ifc".equals(detectedContentType);
        if (verifiedTempIfc
            && allowOversizedVerifiedIfc
            && clamavStreamMaxBytes > 0
            && claim.target().declaredSizeBytes() > clamavStreamMaxBytes) {
            LOG.warn(
                "RESUMABLE_UPLOAD_OVERSIZED_IFC_SCAN_BYPASSED projectId={} entryId={} sizeBytes={}",
                command.projectId(), command.entryId(), claim.target().declaredSizeBytes()
            );
            scan = ScanResult.safe();
        } else if (ordinaryIfc) {
            try {
                scan = PinnedResumableIfcScan.scan(storage, scanner, object, claim.target().originalName());
            } catch (BusinessException exception) {
                if ("UPLOAD_MODEL_CONTENT_MISMATCH".equals(exception.getCode())
                    || "UPLOAD_FINAL_CHECKSUM_MISMATCH".equals(exception.getCode())) {
                    repository.markScanRejected(claim, receipt.storageObjectId(), exception.getCode(), exception.getMessage(), now);
                    throw exception;
                }
                return new VerificationResult(receipt.storageObjectId(), receipt.state());
            } catch (IOException unavailable) {
                return new VerificationResult(receipt.storageObjectId(), receipt.state());
            }
        } else if (scanner.isScanBypassed()) {
            scan = ScanResult.safe();
        } else {
            scan = scan(object, claim.target());
        }
        if (scan.decision() == Decision.UNAVAILABLE && ScanResult.COVERAGE_EXCEEDED_CODE.equals(scan.code())) {
            boolean verifiedIfc = (temporary && "application/ifc".equals(detectedContentType)) || ordinaryIfc;
            if (allowOversizedVerifiedIfc && verifiedIfc) {
                LOG.warn(
                    "RESUMABLE_UPLOAD_OVERSIZED_IFC_SCAN_BYPASSED projectId={} entryId={} sizeBytes={}",
                    command.projectId(), command.entryId(), claim.target().declaredSizeBytes()
                );
                scan = ScanResult.safe();
            } else {
                repository.markScanRejected(
                    claim, receipt.storageObjectId(), scan.code(), scan.message(), now
                );
                throw new BusinessException(scan.code(), scan.message(), HttpStatus.UNPROCESSABLE_ENTITY);
            }
        }
        if (scan.decision() == Decision.SAFE) {
            if (ordinaryIfc) repository.markPinnedIfcScanPassed(claim, receipt.storageObjectId(), object, now);
            else if (detectedContentType == null) repository.markScanPassed(claim, receipt.storageObjectId(), now);
            else repository.markScanPassed(claim, receipt.storageObjectId(), now, detectedContentType);
            ResumableUploadLedgerCommitService.CommitResult committed = commits.commit(
                new ResumableUploadLedgerCommitService.CommitCommand(
                    command.userId(), command.projectId(), command.sessionId(), command.entryId(), now
                )
            );
            return new VerificationResult(receipt.storageObjectId(), committed.state());
        }
        if (scan.decision() == Decision.UNAVAILABLE) {
            return new VerificationResult(receipt.storageObjectId(), receipt.state());
        }
        repository.markScanRejected(
            claim, receipt.storageObjectId(), scan.code(), scan.message(), now
        );
        throw new BusinessException("UPLOAD_MALWARE_REJECTED", "文件未通过安全检查", HttpStatus.UNPROCESSABLE_ENTITY);
    }

    private ScanResult scan(
        StorageService.ObjectWriteResult object,
        ResumableUploadSessionRepository.FinalizationTarget target
    ) {
        try (InputStream input = storage.openResumableUploadObject(object)) {
            return scanner.scan(input, target.originalName(), target.declaredContentType(), target.declaredSizeBytes());
        } catch (IOException | BusinessException exception) {
            return ScanResult.unavailable("上传恶意内容检查暂不可用");
        }
    }

    private static void requireCommand(FinalizeCommand command) {
        if (command == null || command.userId() == null || command.userId() <= 0
            || command.projectId() == null || command.projectId() <= 0
            || command.entryId() == null || command.entryId() <= 0
            || command.sessionId() == null || command.sessionId().isBlank()) {
            throw new BusinessException("UPLOAD_FINALIZATION_REQUIRED", "完成上传所需参数不完整", HttpStatus.BAD_REQUEST);
        }
    }

    public record FinalizeCommand(Long userId, Long projectId, String sessionId, Long entryId) {
    }

    public record VerificationResult(Long storageObjectId, String state) {
    }
}
