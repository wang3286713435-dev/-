package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadScannerProperties;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadDocumentTypeDetector;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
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

    public Proof verify(long projectId, long fileId) {
        require("CLAMAV".equalsIgnoreCase(scannerProperties.getScannerMode()), "STORAGE_CONTENT_SCANNER_UNAVAILABLE");
        var rows=jdbc.queryForList("""
            SELECT source.id,source.row_version,source.source_locator,source.size_bytes,source.source_mtime_millis,
              mapping.nas_path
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
              AND source.content_state IN ('NEW_CONTENT_READY','CONTENT_CHANGE_READY')
            """,new MapSqlParameterSource("projectId",projectId).addValue("fileId",fileId));
        require(rows.size()==1,"STORAGE_CONTENT_SOURCE_NOT_READY");
        Map<String,Object> source=rows.getFirst();
        long size=number(source,"size_bytes");
        require(size>0 && size<=MAX_BYTES,"STORAGE_CONTENT_SCAN_COVERAGE_EXCEEDED");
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
            try (var input=new FilterInputStream(reader.open(root,file,size,before.lastModifiedTime().toMillis(),MAX_BYTES)) {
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
            try(var input=Files.newInputStream(replay)) {
                contentType=new FieldUploadDocumentTypeDetector().detect(input,file.getFileName().toString(),size).contentType();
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
            }) { result=scanner.scan(input,file.getFileName().toString(),contentType,size); }
            require(result!=null && result.decision()!=FieldContentSafetyScanner.Decision.UNAVAILABLE,
                "STORAGE_CONTENT_SCANNER_UNAVAILABLE");
            require(result.decision()==FieldContentSafetyScanner.Decision.SAFE,"STORAGE_CONTENT_SAFETY_REJECTED");
            require(scanned[0]==size,"STORAGE_CONTENT_SCAN_INCOMPLETE");
            var after=Files.readAttributes(file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            require(before.fileKey().equals(after.fileKey()) && after.size()==size
                && before.lastModifiedTime().equals(after.lastModifiedTime()),"STORAGE_CONTENT_SOURCE_CHANGED");
            return new Proof(number(source,"id"),number(source,"row_version"),size,
                before.lastModifiedTime().toMillis(),HexFormat.of().formatHex(digest.digest()),Instant.now());
            } finally { Files.deleteIfExists(replay); }
        } catch(BusinessException failure) { throw failure; }
        catch(Exception failure) { throw new BusinessException("STORAGE_CONTENT_VERIFICATION_UNAVAILABLE",
            "源内容安全校验未完成，本次不会发布新版本。",HttpStatus.PRECONDITION_FAILED); }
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
