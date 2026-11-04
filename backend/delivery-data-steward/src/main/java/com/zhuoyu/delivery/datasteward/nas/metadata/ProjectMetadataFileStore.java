package com.zhuoyu.delivery.datasteward.nas.metadata;

import com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.AdmittedRoot;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;
import static com.zhuoyu.delivery.datasteward.nas.metadata.MetadataFailure.Reason.*;

/** Create-only filesystem operation. SQL intent/version/time must be persisted by the caller first.
 * A successful filesystem write is not a SQL commit; an unknown result must be reconciled by retrying
 * the same frozen document. Update/CAS, permission admission and Spring registration are not provided.
 */
public final class ProjectMetadataFileStore {
    public enum WriteStatus { CREATED, ALREADY_PRESENT }
    public record WriteResult(WriteStatus status, String sha256, long sizeBytes, String fileIdentity) { }
    public record ReadResult(ProjectMetadataDocument document, String sha256, long sizeBytes, String fileIdentity) { }
    private final ProjectMetadataCodec codec;
    private final ProjectMetadataIoPort io;
    public ProjectMetadataFileStore(ProjectMetadataCodec codec, ProjectMetadataIoPort ioPort) {
        this.codec=Objects.requireNonNull(codec); this.io=Objects.requireNonNull(ioPort);
    }
    public WriteResult createOrVerify(AdmittedRoot root, ProjectMetadataDocument document, String operationId) throws MetadataFailure {
        validateOperation(operationId);
        byte[] bytes;
        try { bytes=codec.encode(document); }
        catch (MetadataFailure failure) { throw new MetadataFailure(failure.reason(),operationId,false); }
        var result=io.execute(root,ProjectMetadataIoPort.Operation.CREATE_OR_VERIFY,document.projectId(),bytes,operationId);
        validateReceipt(result,operationId,true);
        if ((result.status()!=ProjectMetadataIoPort.Status.CREATED && result.status()!=ProjectMetadataIoPort.Status.ALREADY_PRESENT)
            || !Arrays.equals(bytes,result.content())) throw new MetadataFailure(INVALID_RESPONSE,operationId,true);
        return new WriteResult(WriteStatus.valueOf(result.status().name()),result.sha256(),result.sizeBytes(),result.fileIdentity());
    }
    public ReadResult read(AdmittedRoot root, long expectedProjectId, String operationId) throws MetadataFailure {
        validateOperation(operationId);
        if (expectedProjectId<=0) throw new MetadataFailure(INVALID_OPERATION,operationId,false);
        var result=io.execute(root,ProjectMetadataIoPort.Operation.READ,expectedProjectId,null,operationId);
        validateReceipt(result,operationId,false);
        if (result.status()!=ProjectMetadataIoPort.Status.READ) throw new MetadataFailure(INVALID_RESPONSE,operationId,false);
        ProjectMetadataDocument document;
        try { document=codec.decode(result.content()); }
        catch (MetadataFailure failure) { throw new MetadataFailure(failure.reason(),operationId,false); }
        if (document.projectId()!=expectedProjectId) throw new MetadataFailure(EXISTING_CONTENT_CONFLICT,operationId,false);
        return new ReadResult(document,result.sha256(),result.sizeBytes(),result.fileIdentity());
    }
    static void validateOperation(String operationId) throws MetadataFailure {
        if (operationId==null || !operationId.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,95}"))
            throw new MetadataFailure(INVALID_OPERATION);
    }
    private static void validateReceipt(ProjectMetadataIoPort.Result value,String operationId,boolean mayWrite) throws MetadataFailure {
        if (value==null || value.status()==null || value.content().length>ProjectMetadataCodec.MAX_BYTES
            || value.sizeBytes()!=value.content().length || !sha256(value.content()).equals(value.sha256())
            || value.fileIdentity()==null || !value.fileIdentity().matches("[0-9]+:[0-9]+"))
            throw new MetadataFailure(INVALID_RESPONSE,operationId,mayWrite);
    }
    static String sha256(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("SHA256_UNAVAILABLE"); }
    }
}
