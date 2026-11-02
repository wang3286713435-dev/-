package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadScannerProperties;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadDocumentTypeDetector;
import com.zhuoyu.delivery.datasteward.nas.intake.content.NasIntakeClamAvScanner;
import com.zhuoyu.delivery.datasteward.nas.intake.content.NasIntakeScannerProperties;
import com.zhuoyu.delivery.datasteward.nas.intake.content.NasProjectContentTypeDetector;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/** Recovery publishes only the exact bytes consumed by the configured full-content scanner. */
@Component
public class NasGenerationContentSafetyVerifier {
    static final long MAX_BYTES = 100L * 1024 * 1024;
    private final NamedParameterJdbcTemplate jdbc;
    private final FieldContentSafetyScanner scanner;
    private final FieldUploadScannerProperties scannerProperties;
    private final PinnedNasSourceReader reader;
    private final String storeDigest;
    private final boolean allowLocal;
    private NasIntakeClamAvScanner intakeScanner;

    public NasGenerationContentSafetyVerifier(NamedParameterJdbcTemplate jdbc, FieldContentSafetyScanner scanner,
        FieldUploadScannerProperties scannerProperties, ObjectMapper mapper,
        @Value("${delivery.storage.objectification.safety.source-reader:}") String helper,
        @Value("${delivery.storage.objectification.safety.source-reader-sha256:}") String helperSha,
        @Value("${delivery.storage.objectification.safety.python-executable:/usr/bin/python3}") String python,
        @Value("${delivery.storage.objectification.safety.python-executable-sha256:}") String pythonSha,
        @Value("${delivery.storage.objectification.safety.expected-nas-store-digest:}") String storeDigest,
        @Value("${delivery.storage.objectification.safety.allow-local-test-filesystem:false}") boolean allowLocal) {
        this.jdbc=jdbc;
        this.scanner=scanner;
        this.scannerProperties=scannerProperties;
        this.reader=new PinnedNasSourceReader(mapper,helper,helperSha,python,pythonSha);
        this.storeDigest=storeDigest;
        this.allowLocal=allowLocal;
    }

    @Autowired
    public void configureIntakeScanner(NasIntakeScannerProperties properties) {
        this.intakeScanner=new NasIntakeClamAvScanner(properties);
    }

    // Package-scoped test seam; production always constructs the dedicated scanner from qualification settings.
    void configureIntakeScanner(NasIntakeClamAvScanner scanner) {
        this.intakeScanner=java.util.Objects.requireNonNull(scanner);
    }

    public Proof verify(long projectId, long fileId) {
        try (var content=prepare(projectId,fileId)) { return content.proof(); }
        catch(IOException failure) { throw unavailable(); }
    }

    public VerifiedContent prepare(long projectId, long fileId) {
        return prepare(projectId,fileId,false,false);
    }

    public VerifiedContent prepareForRepair(long projectId, long fileId) {
        return prepare(projectId,fileId,true,false);
    }

    /** All-file project intake; ordinary generation and repair retain their existing policies. */
    public VerifiedContent prepareForIntake(long projectId, long fileId) {
        return prepare(projectId,fileId,false,true);
    }

    private VerifiedContent prepare(long projectId, long fileId, boolean integrityRepair, boolean projectIntake) {
        long maximumBytes=MAX_BYTES;
        if(projectIntake) {
            require(intakeScanner!=null && intakeScanner.qualifiedMaxBytes()>0,"STORAGE_CONTENT_SCANNER_UNQUALIFIED");
            maximumBytes=intakeScanner.qualifiedMaxBytes();
        } else {
            require("CLAMAV".equalsIgnoreCase(scannerProperties.getScannerMode()), "STORAGE_CONTENT_SCANNER_UNAVAILABLE");
        }
        final long maxBytes=maximumBytes;
        var rows=jdbc.queryForList("""
            SELECT source.id,source.row_version,source.source_locator,source.size_bytes,source.source_mtime_millis,
              mapping.nas_path,source.content_state,file.checksum AS current_file_checksum
            FROM data_file_source_bindings source
            JOIN data_file_resources file ON file.id=source.file_id AND file.project_id=source.project_id
              AND file.deleted=0 AND file.logical_quarantine_record_id IS NULL
            JOIN core_projects project ON project.id=file.project_id AND project.deleted=0 AND project.status='ACTIVE'
            JOIN data_asset_project_path_mappings mapping ON mapping.id=source.mapping_id
              AND mapping.project_id=source.project_id AND mapping.deleted=0 AND mapping.enabled=1
              AND mapping.provider_code='NAS'
            WHERE source.file_id=:fileId AND source.project_id=:projectId AND source.deleted=0
              AND source.source_state='SOURCE_ACTIVE' AND source.authority_mode='NAS_SOURCE'
              AND source.source_provider='NAS' AND source.stable_observation_count>=2
              AND (source.content_state IN ('NEW_CONTENT_READY','CONTENT_CHANGE_READY')
                OR (:allowInSync=TRUE AND source.content_state='IN_SYNC'))
            """,new MapSqlParameterSource("projectId",projectId).addValue("fileId",fileId)
                .addValue("allowInSync",integrityRepair || projectIntake));
        require(rows.size()==1,"STORAGE_CONTENT_SOURCE_NOT_READY");
        Map<String,Object> source=rows.getFirst();
        long size=number(source,"size_bytes");
        require((projectIntake ? size>=0 : size>0) && size<=maxBytes,"STORAGE_CONTENT_SCAN_COVERAGE_EXCEEDED");
        Path root=Path.of(source.get("nas_path").toString()).toAbsolutePath().normalize();
        Path file=Path.of(source.get("source_locator").toString()).toAbsolutePath().normalize();
        require(file.startsWith(root) && !file.equals(root),"STORAGE_CONTENT_SOURCE_NOT_READY");
        try {
            var store=Files.getFileStore(root);
            SameContentReadRepairVerifier.requireTrustedMount(store.name(),store.type(),storeDigest,allowLocal);
            var before=Files.readAttributes(file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            require(before.isRegularFile() && before.fileKey()!=null && before.size()==size
                && before.lastModifiedTime().toMillis()==number(source,"source_mtime_millis"),"STORAGE_CONTENT_SOURCE_CHANGED");
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            long[] count={0};
            Path temporaryDirectory=scannerProperties.getTemporaryDirectory();
            Files.createDirectories(temporaryDirectory);
            Path replay=Files.createTempFile(temporaryDirectory,"nas-generation-",".bin");
            try {
            try (var input=new FilterInputStream(openSource(root,file,size,before.lastModifiedTime().toMillis(),maxBytes,projectIntake)) {
                @Override public int read() throws IOException {
                    int value=in.read();
                    if(value>=0){digest.update((byte)value);count[0]++;}
                    return value;
                }
                @Override public int read(byte[] bytes,int offset,int length) throws IOException {
                    int read=in.read(bytes,offset,length);
                    if(read>0){digest.update(bytes,offset,read);count[0]+=read;}
                    return read;
                }
            }) { Files.copy(input,replay,StandardCopyOption.REPLACE_EXISTING); }
            require(count[0]==size,"STORAGE_CONTENT_SCAN_INCOMPLETE");
            String contentType;
            boolean archiveOnly=false;
            try(var input=Files.newInputStream(replay)) {
                if(projectIntake) {
                    var detected=new NasProjectContentTypeDetector().detect(input,size);
                    contentType=detected.contentType();archiveOnly=detected.archiveOnly();
                } else {
                    contentType=new FieldUploadDocumentTypeDetector().detect(input,file.getFileName().toString(),size).contentType();
                }
            } catch(BusinessException rejected) {
                throw new BusinessException("STORAGE_CONTENT_SAFETY_REJECTED",
                    "源内容安全校验未完成，本次不会发布新版本。",HttpStatus.PRECONDITION_FAILED);
            }
            long[] scanned={0};
            FieldContentSafetyScanner.ScanResult result;
            try(var input=new FilterInputStream(Files.newInputStream(replay)) {
                @Override public int read() throws IOException {
                    int value=in.read();if(value>=0)scanned[0]++;return value;
                }
                @Override public int read(byte[] bytes,int offset,int length) throws IOException {
                    int read=in.read(bytes,offset,length);if(read>0)scanned[0]+=read;return read;
                }
            }) { result=(projectIntake ? intakeScanner : scanner).scan(input,file.getFileName().toString(),contentType,size); }
            require(result==null || !FieldContentSafetyScanner.ScanResult.COVERAGE_EXCEEDED_CODE.equals(result.code()),
                "STORAGE_CONTENT_SCAN_COVERAGE_EXCEEDED");
            require(result!=null && result.decision()!=FieldContentSafetyScanner.Decision.UNAVAILABLE,
                "STORAGE_CONTENT_SCANNER_UNAVAILABLE");
            require(result.decision()==FieldContentSafetyScanner.Decision.SAFE,"STORAGE_CONTENT_SAFETY_REJECTED");
            require(scanned[0]==size,"STORAGE_CONTENT_SCAN_INCOMPLETE");
            var after=Files.readAttributes(file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            require(before.fileKey().equals(after.fileKey()) && after.size()==size
                && before.lastModifiedTime().equals(after.lastModifiedTime()),"STORAGE_CONTENT_SOURCE_CHANGED");
            String checksum=HexFormat.of().formatHex(digest.digest());
            if(projectIntake && "IN_SYNC".equals(source.get("content_state"))) {
                Object currentChecksum=source.get("current_file_checksum");
                require(currentChecksum instanceof String value && value.matches("[0-9a-fA-F]{64}")
                    && checksum.equalsIgnoreCase(value),"STORAGE_CONTENT_SOURCE_CHANGED");
            }
            var proof=new Proof(number(source,"id"),number(source,"row_version"),size,
                before.lastModifiedTime().toMillis(),checksum,Instant.now());
            FileChannel channel=FileChannel.open(replay,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS);
            try {
                require(proof.checksum().equals(hash(Channels.newInputStream(channel))),"STORAGE_CONTENT_SOURCE_CHANGED");
                channel.position(0);
                // Keep only the read-only descriptor; NAS replacement cannot replace this payload.
                Files.delete(replay);
                return new VerifiedContent(projectId,fileId,proof,contentType,integrityRepair,projectIntake,archiveOnly,channel,
                    ()->requireCurrentSource(root,file,before,proof,maxBytes,projectIntake));
            } catch(Exception failure) { channel.close();throw failure; }
            } finally { Files.deleteIfExists(replay); }
        } catch(BusinessException failure) { throw failure; }
        catch(Exception failure) { throw unavailable(); }
    }

    private InputStream openSource(Path root,Path file,long size,long mtime,long maxBytes,boolean projectIntake) throws IOException {
        return projectIntake ? reader.openForIntake(root,file,size,mtime,maxBytes) : reader.open(root,file,size,mtime,maxBytes);
    }

    private void requireCurrentSource(Path root,Path file,BasicFileAttributes expected,Proof proof,long maxBytes,boolean projectIntake) {
        try {
            var store=Files.getFileStore(root);
            SameContentReadRepairVerifier.requireTrustedMount(store.name(),store.type(),storeDigest,allowLocal);
            requireIdentity(file,expected);
            try(var input=openSource(root,file,proof.sizeBytes(),proof.sourceMtimeMillis(),maxBytes,projectIntake)) {
                require(proof.checksum().equals(hash(input)),"STORAGE_CONTENT_SOURCE_CHANGED");
            }
            requireIdentity(file,expected);
        } catch(BusinessException failure) { throw failure; }
        catch(Exception failure) { throw unavailable(); }
    }

    private static void requireIdentity(Path file,BasicFileAttributes expected) throws IOException {
        var current=Files.readAttributes(file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        require(current.isRegularFile() && expected.fileKey().equals(current.fileKey())
            && expected.size()==current.size() && expected.lastModifiedTime().equals(current.lastModifiedTime()),
            "STORAGE_CONTENT_SOURCE_CHANGED");
    }

    private static String hash(InputStream input) throws Exception {
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        byte[] buffer=new byte[64*1024];int count;
        while((count=input.read(buffer))!=-1)if(count>0)digest.update(buffer,0,count);
        return HexFormat.of().formatHex(digest.digest());
    }

    private static BusinessException unavailable() {
        return new BusinessException("STORAGE_CONTENT_VERIFICATION_UNAVAILABLE",
            "源内容安全校验未完成，本次不会发布新版本。",HttpStatus.PRECONDITION_FAILED);
    }

    public static final class VerifiedContent implements AutoCloseable {
        private final long projectId;
        private final long fileId;
        private final Proof proof;
        private final String contentType;
        private final boolean integrityRepair;
        private final boolean projectIntake;
        private final boolean archiveOnly;
        private final FileChannel channel;
        private final Runnable sourceGuard;
        private boolean opened;

        private VerifiedContent(long projectId,long fileId,Proof proof,String contentType,boolean integrityRepair,boolean projectIntake,boolean archiveOnly,
            FileChannel channel,Runnable sourceGuard) {
            this.projectId=projectId;this.fileId=fileId;this.proof=proof;this.contentType=contentType;
            this.integrityRepair=integrityRepair;
            this.projectIntake=projectIntake;this.archiveOnly=archiveOnly;
            this.channel=channel;this.sourceGuard=sourceGuard;
        }
        public Proof proof(){return proof;}
        public String contentType(){return contentType;}
        public boolean integrityRepair(){return integrityRepair;}
        public boolean projectIntake(){return projectIntake;}
        /** Permits idempotent re-verification, never publication with a different current checksum. */
        public boolean allowsInSync(){return integrityRepair || projectIntake;}
        /** Additional original-file execution/embedding restriction; false never grants preview permission. */
        public boolean archiveOnly(){return archiveOnly;}
        public void requireTarget(long projectId,long fileId,long bindingId,long rowVersion,long size,long mtime) {
            require(channel.isOpen() && this.projectId==projectId && this.fileId==fileId
                && proof.sourceBindingId()==bindingId && proof.sourceRowVersion()==rowVersion
                && proof.sizeBytes()==size && proof.sourceMtimeMillis()==mtime,"STORAGE_CONTENT_SOURCE_CHANGED");
        }
        public void requireCurrentSource(){require(channel.isOpen(),"STORAGE_CONTENT_SOURCE_CHANGED");sourceGuard.run();}
        public synchronized InputStream openUploadStream() throws IOException {
            require(channel.isOpen() && !opened,"STORAGE_CONTENT_SOURCE_CHANGED");
            opened=true;channel.position(0);
            return new FilterInputStream(Channels.newInputStream(channel)) {
                @Override public void close() { /* The verified-content scope owns the descriptor. */ }
            };
        }
        @Override public void close() throws IOException {channel.close();}
    }

    private static long number(Map<String,Object> row,String key){return ((Number)row.get(key)).longValue();}
    private static void require(boolean condition,String code){
        if(!condition)throw new BusinessException(code,"源内容安全校验未完成，本次不会发布新版本。",HttpStatus.PRECONDITION_FAILED);
    }

    public record Proof(long sourceBindingId,long sourceRowVersion,long sizeBytes,long sourceMtimeMillis,
                        String checksum,Instant observedAt) {
        public void requireSameMirror(StorageService.ObjectMirrorResult mirror) {
            require(mirror!=null && mirror.sourceBindingId()!=null && mirror.sourceBindingId()==sourceBindingId
                && mirror.sourceBindingRowVersion()!=null && mirror.sourceBindingRowVersion()==sourceRowVersion
                && mirror.sourceMtimeMillis()!=null && mirror.sourceMtimeMillis()==sourceMtimeMillis
                && mirror.sizeBytes()!=null && mirror.sizeBytes()==sizeBytes
                && checksum.equalsIgnoreCase(mirror.checksum()),"STORAGE_CONTENT_SOURCE_CHANGED");
        }
    }
}
