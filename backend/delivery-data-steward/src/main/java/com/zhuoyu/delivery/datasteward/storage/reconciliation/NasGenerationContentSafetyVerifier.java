package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadScannerProperties;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadDocumentTypeDetector;
import com.zhuoyu.delivery.datasteward.nas.intake.content.NasIntakeClamAvScanner;
import com.zhuoyu.delivery.datasteward.nas.intake.content.NasIntakeScannerProperties;
import com.zhuoyu.delivery.datasteward.nas.intake.content.NasProjectContentTypeDetector;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.AdmittedRoot;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort.Kind;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.ResumableNasInventoryReader.Entry;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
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
import java.util.List;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/** Recovery stays strictly scanned; admitted NAS intake records uncovered content separately from integrity. */
@Component
public class NasGenerationContentSafetyVerifier {
    static final long MAX_BYTES = 100L * 1024 * 1024;
    private static final Semaphore LARGE_INTAKE_SLOT=new Semaphore(1,true);
    private final NamedParameterJdbcTemplate jdbc;
    private final FieldContentSafetyScanner scanner;
    private final FieldUploadScannerProperties scannerProperties;
    private final PinnedNasSourceReader reader;
    private final String storeDigest;
    private final boolean allowLocal;
    private NasIntakeClamAvScanner intakeScanner;
    private long intakeMaximumBytes=32L*1024*1024*1024;

    @Value("${delivery.storage.nas-intake.content.max-file-bytes:34359738368}")
    public void setIntakeMaximumBytes(long value) {
        if(value<1 || value>5L*1024*1024*1024*1024) throw new IllegalArgumentException("Invalid NAS intake capacity");
        this.intakeMaximumBytes=value;
    }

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

    /** Production Worker entry point: bind every read to this run's admitted root and inventory node. */
    public VerifiedContent prepareForIntake(long projectId,long fileId,AdmittedRoot admitted,Entry entry) {
        require(admitted!=null && entry!=null,"STORAGE_CONTENT_SOURCE_CHANGED");
        return prepare(projectId,fileId,false,true,admitted,entry);
    }

    private VerifiedContent prepare(long projectId, long fileId, boolean integrityRepair, boolean projectIntake) {
        return prepare(projectId,fileId,integrityRepair,projectIntake,null,null);
    }

    private VerifiedContent prepare(long projectId,long fileId,boolean integrityRepair,boolean projectIntake,
        AdmittedRoot admitted,Entry entry) {
        long maximumBytes=MAX_BYTES;
        if(projectIntake) {
            maximumBytes=intakeScanner==null?0:intakeScanner.qualifiedMaxBytes();
        } else {
            require("CLAMAV".equalsIgnoreCase(scannerProperties.getScannerMode()), "STORAGE_CONTENT_SCANNER_UNAVAILABLE");
        }
        final long scannerMaximumBytes=maximumBytes;
        final long maxBytes=projectIntake?intakeMaximumBytes:scannerMaximumBytes;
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
            FrozenIntakeBinding frozen=admitted==null?null:FrozenIntakeBinding.capture(admitted,entry,root,file);
            if(frozen!=null) {
                require(size==entry.sizeBytes() && number(source,"source_mtime_millis")==entry.modifiedAt().toEpochMilli(),
                    "STORAGE_CONTENT_SOURCE_CHANGED");
            }
            var store=Files.getFileStore(root);
            SameContentReadRepairVerifier.requireTrustedMount(store.name(),store.type(),storeDigest,allowLocal);
            var before=frozen==null?Files.readAttributes(file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS):frozen.fileAttributes();
            require(before.isRegularFile() && before.fileKey()!=null && before.size()==size
                && before.lastModifiedTime().toMillis()==number(source,"source_mtime_millis"),"STORAGE_CONTENT_SOURCE_CHANGED");
            long attemptBound=intakeScanner==null?0:Math.max(scannerMaximumBytes,intakeScanner.attemptMaxBytes());
            if(projectIntake && size>Math.min(MAX_BYTES,attemptBound>0?attemptBound:MAX_BYTES)) {
                return prepareStreamingIntake(projectId,fileId,root,file,size,before,source,maxBytes,frozen);
            }
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            long[] count={0};
            Path temporaryDirectory=scannerProperties.getTemporaryDirectory();
            Files.createDirectories(temporaryDirectory);
            Path replay=Files.createTempFile(temporaryDirectory,"nas-generation-",".bin");
            try {
            try (var input=new FilterInputStream(openSource(root,file,size,before.lastModifiedTime().toMillis(),maxBytes,projectIntake,frozen)) {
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
            String checksum=HexFormat.of().formatHex(digest.digest());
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
            ScanEvidence evidence;
            if(projectIntake) {
                evidence=scanProjectIntake(()->Files.newInputStream(replay),file.getFileName().toString(),contentType,size,checksum);
            } else {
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
            require(result==null || !FieldContentSafetyScanner.ScanResult.COVERAGE_EXCEEDED_CODE.equals(result.code()),
                "STORAGE_CONTENT_SCAN_COVERAGE_EXCEEDED");
            require(result!=null && result.decision()!=FieldContentSafetyScanner.Decision.UNAVAILABLE,
                "STORAGE_CONTENT_SCANNER_UNAVAILABLE");
            require(result.decision()==FieldContentSafetyScanner.Decision.SAFE,"STORAGE_CONTENT_SAFETY_REJECTED");
            require(scanned[0]==size,"STORAGE_CONTENT_SCAN_INCOMPLETE");
            evidence=new ScanEvidence("SAFE",Instant.now());
            }
            var after=Files.readAttributes(file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            require(before.fileKey().equals(after.fileKey()) && after.size()==size
                && before.lastModifiedTime().equals(after.lastModifiedTime()),"STORAGE_CONTENT_SOURCE_CHANGED");
            if(frozen!=null)frozen.requireCurrent(root,file);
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
                    ()->requireCurrentSource(root,file,before,proof,maxBytes,projectIntake,frozen),evidence);
            } catch(Exception failure) { channel.close();throw failure; }
            } finally { Files.deleteIfExists(replay); }
        } catch(BusinessException failure) { throw failure; }
        catch(Exception failure) { throw unavailable(); }
    }

    private VerifiedContent prepareStreamingIntake(long projectId,long fileId,Path root,Path file,long size,
        BasicFileAttributes before,Map<String,Object> source,long maxBytes,FrozenIntakeBinding frozen) throws Exception {
        require(LARGE_INTAKE_SLOT.tryAcquire(),"NAS_INTAKE_LARGE_FILE_BUSY");
        boolean transferred=false;
        try {
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            byte[] prefix;
            long count;
            try(var input=openSource(root,file,size,before.lastModifiedTime().toMillis(),maxBytes,true,frozen)) {
                prefix=input.readNBytes((int)Math.min(size,NasProjectContentTypeDetector.MAX_PREFIX_BYTES));
                digest.update(prefix);count=prefix.length;
                byte[] buffer=new byte[64*1024];int read;
                while((read=input.read(buffer))!=-1) if(read>0) {digest.update(buffer,0,read);count=Math.addExact(count,read);}
            }
            require(count==size,"STORAGE_CONTENT_SCAN_INCOMPLETE");
            requireIdentity(file,before);
            if(frozen!=null) frozen.requireCurrent(root,file);
            String checksum=HexFormat.of().formatHex(digest.digest());
            if("IN_SYNC".equals(source.get("content_state"))) {
                Object current=source.get("current_file_checksum");
                require(current instanceof String value && value.matches("[0-9a-fA-F]{64}")
                    && checksum.equalsIgnoreCase(value),"STORAGE_CONTENT_SOURCE_CHANGED");
            }
            var detected=new NasProjectContentTypeDetector().detectPrefix(prefix,size);
            var evidence=scanProjectIntake(()->openSource(root,file,size,before.lastModifiedTime().toMillis(),maxBytes,true,frozen),
                file.getFileName().toString(),detected.contentType(),size,checksum);
            requireIdentity(file,before);
            if(frozen!=null)frozen.requireCurrent(root,file);
            var proof=new Proof(number(source,"id"),number(source,"row_version"),size,
                before.lastModifiedTime().toMillis(),checksum,Instant.now());
            var result=new VerifiedContent(projectId,fileId,proof,detected.contentType(),detected.archiveOnly(),
                ()->requireCurrentSource(root,file,before,proof,maxBytes,true,frozen),
                ()->openSource(root,file,size,before.lastModifiedTime().toMillis(),maxBytes,true,frozen),evidence);
            transferred=true;
            return result;
        } finally {if(!transferred) LARGE_INTAKE_SLOT.release();}
    }

    private record ScanEvidence(String state,Instant scannedAt) {
        static ScanEvidence notScanned(){return new ScanEvidence("NOT_SCANNED",null);}
    }

    private ScanEvidence scanProjectIntake(StreamSource source,String name,String type,long size,String checksum) throws Exception {
        if(intakeScanner==null)return ScanEvidence.notScanned();
        long qualified=intakeScanner.qualifiedMaxBytes();
        long bound=Math.max(qualified,intakeScanner.attemptMaxBytes());
        if(size>bound)return ScanEvidence.notScanned();
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        long[] count={0};
        FieldContentSafetyScanner.ScanResult result;
        try(var input=new FilterInputStream(source.open()) {
            @Override public int read() throws IOException {
                int value=in.read();if(value>=0){digest.update((byte)value);count[0]++;}return value;
            }
            @Override public int read(byte[] bytes,int offset,int length) throws IOException {
                int read=in.read(bytes,offset,length);if(read>0){digest.update(bytes,offset,read);count[0]+=read;}return read;
            }
            @Override public long skip(long bytes){return 0;}
        }) {
            result=qualified>0?intakeScanner.scan(input,name,type,size):intakeScanner.scanBestEffort(input,name,type,size);
        } catch(IOException incomplete) {return ScanEvidence.notScanned();}
        if(result!=null && result.decision()==FieldContentSafetyScanner.Decision.REJECTED) {
            require(!"FIELD_UPLOAD_SIZE_MISMATCH".equals(result.code()),"STORAGE_CONTENT_SCAN_INCOMPLETE");
            throw new BusinessException("STORAGE_CONTENT_SAFETY_REJECTED","文件未通过恶意内容检查。",HttpStatus.PRECONDITION_FAILED);
        }
        boolean safe=result!=null && result.decision()==FieldContentSafetyScanner.Decision.SAFE
            && qualified>0 && size<=qualified && count[0]==size
            && checksum.equals(HexFormat.of().formatHex(digest.digest()));
        return safe?new ScanEvidence("SAFE",Instant.now()):ScanEvidence.notScanned();
    }

    private InputStream openSource(Path root,Path file,long size,long mtime,long maxBytes,boolean projectIntake,FrozenIntakeBinding frozen) throws IOException {
        if(frozen!=null)return reader.openForIntake(root,file,size,mtime,maxBytes,frozen.admitted().authority(),
            frozen.authorityAttributes(),frozen.rootAttributes(),frozen.fileAttributes());
        return projectIntake ? reader.openForIntake(root,file,size,mtime,maxBytes) : reader.open(root,file,size,mtime,maxBytes);
    }

    private void requireCurrentSource(Path root,Path file,BasicFileAttributes expected,Proof proof,long maxBytes,boolean projectIntake,FrozenIntakeBinding frozen) {
        try {
            if(frozen!=null)frozen.requireCurrent(root,file);
            var store=Files.getFileStore(root);
            SameContentReadRepairVerifier.requireTrustedMount(store.name(),store.type(),storeDigest,allowLocal);
            requireIdentity(file,expected);
            try(var input=openSource(root,file,proof.sizeBytes(),proof.sourceMtimeMillis(),maxBytes,projectIntake,frozen)) {
                require(proof.checksum().equals(hash(input)),"STORAGE_CONTENT_SOURCE_CHANGED");
            }
            requireIdentity(file,expected);
            if(frozen!=null)frozen.requireCurrent(root,file);
        } catch(BusinessException failure) { throw failure; }
        catch(Exception failure) { throw unavailable(); }
    }

    /** Attributes are captured once, checked against frozen identities, and never replaced for native reads. */
    private record FrozenIntakeBinding(AdmittedRoot admitted,Entry entry,BasicFileAttributes authorityAttributes,
        BasicFileAttributes rootAttributes,BasicFileAttributes fileAttributes) {
        static FrozenIntakeBinding capture(AdmittedRoot admitted,Entry entry,Path mapping,Path file) throws IOException {
            require(admitted!=null && entry!=null && admitted.admissionId()!=null && !admitted.admissionId().isBlank()
                && digest(admitted.authorityIdentity()) && digest(admitted.rootIdentity())
                && admitted.storeName()!=null && !admitted.storeName().isBlank()
                && admitted.storeType()!=null && !admitted.storeType().isBlank()
                && canonical(admitted.authority()) && canonical(admitted.root())
                && admitted.root().startsWith(admitted.authority()) && !admitted.root().equals(admitted.authority())
                && admitted.root().equals(mapping),"STORAGE_CONTENT_SOURCE_CHANGED");
            String relative=entry.relativePath();
            require(entry.kind()==Kind.FILE && entry.exclusionReason()==null && entry.modifiedAt()!=null
                && entry.sizeBytes()>=0 && digest(entry.identity()) && relative!=null && !relative.isEmpty()
                && !relative.contains("\\") && !relative.contains("\0"),"STORAGE_CONTENT_SOURCE_CHANGED");
            Path relativePath=Path.of(relative);
            require(!relativePath.isAbsolute() && relativePath.normalize().equals(relativePath)
                && relativePath.toString().equals(relative) && !relative.equals(".")
                && java.util.stream.StreamSupport.stream(relativePath.spliterator(),false)
                    .noneMatch(segment->segment.toString().equals("..") || segment.toString().equals("."))
                && admitted.root().resolve(relativePath).equals(file),"STORAGE_CONTENT_SOURCE_CHANGED");
            var authority=directoryAttributes(admitted.authority());
            var project=directoryAttributes(admitted.root());
            var attributes=Files.readAttributes(file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            require(attributes.isRegularFile() && !attributes.isSymbolicLink() && attributes.fileKey()!=null
                && attributes.size()==entry.sizeBytes() && attributes.lastModifiedTime().toInstant().equals(entry.modifiedAt()),
                "STORAGE_CONTENT_SOURCE_CHANGED");
            for(Path path:List.of(admitted.authority(),admitted.root(),file)) {
                var store=Files.getFileStore(path);
                require(admitted.storeName().equals(store.name()) && admitted.storeType().equals(store.type()),
                    "STORAGE_CONTENT_SOURCE_CHANGED");
            }
            var authorityId=PinnedNasSourceReader.parseIdentity(authority);
            var rootId=PinnedNasSourceReader.parseIdentity(project);
            var nodeId=PinnedNasSourceReader.parseIdentity(attributes);
            require(authorityId.dev().equals(rootId.dev()) && rootId.dev().equals(nodeId.dev()),"STORAGE_CONTENT_SOURCE_CHANGED");
            String authorityDigest=directoryDigest(admitted.storeName()+"\0"+admitted.storeType(),authority);
            require(admitted.authorityIdentity().equals(authorityDigest)
                && admitted.rootIdentity().equals(directoryDigest(authorityDigest,project))
                && entry.identity().equals(shaText("nas-intake-node-v1\0"+admitted.rootIdentity()+"\0"+nodeId.dev()+"\0"+nodeId.ino())),
                "STORAGE_CONTENT_SOURCE_CHANGED");
            return new FrozenIntakeBinding(admitted,entry,authority,project,attributes);
        }
        void requireCurrent(Path root,Path file) throws IOException {
            // Revalidation must not replace this record's original descriptor expectations.
            capture(admitted,entry,root,file);
        }
        private static boolean canonical(Path path) throws IOException {
            return path!=null && path.isAbsolute() && path.normalize().equals(path) && path.toRealPath().equals(path);
        }
        private static BasicFileAttributes directoryAttributes(Path path) throws IOException {
            var attributes=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            require(attributes.isDirectory() && !attributes.isSymbolicLink() && attributes.fileKey()!=null
                && attributes.creationTime().toInstant().isAfter(Instant.EPOCH),"STORAGE_CONTENT_SOURCE_CHANGED");
            return attributes;
        }
        private static boolean digest(String value){return value!=null && value.matches("[0-9a-f]{64}");}
        private static String directoryDigest(String parent,BasicFileAttributes attributes) {
            return shaText("nas-root-v1\0"+parent+"\0"+attributes.fileKey()+"\0"+attributes.creationTime().toInstant());
        }
        private static String shaText(String value) {
            try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
            catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
        }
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
        private final StreamSource streamingSource;
        private final Instant scannedAt;
        private final String scanState;
        private InputStream streamingInput;
        private boolean closed;
        private boolean opened;

        private VerifiedContent(long projectId,long fileId,Proof proof,String contentType,boolean integrityRepair,boolean projectIntake,boolean archiveOnly,
            FileChannel channel,Runnable sourceGuard,ScanEvidence evidence) {
            this.projectId=projectId;this.fileId=fileId;this.proof=proof;this.contentType=contentType;
            this.integrityRepair=integrityRepair;
            this.projectIntake=projectIntake;this.archiveOnly=archiveOnly;
            this.channel=channel;this.sourceGuard=sourceGuard;
            this.streamingSource=null;this.scannedAt=evidence.scannedAt();this.scanState=evidence.state();
        }
        private VerifiedContent(long projectId,long fileId,Proof proof,String contentType,boolean archiveOnly,
            Runnable sourceGuard,StreamSource source,ScanEvidence evidence) {
            this.projectId=projectId;this.fileId=fileId;this.proof=proof;this.contentType=contentType;
            this.integrityRepair=false;this.projectIntake=true;this.archiveOnly=archiveOnly;
            this.channel=null;this.sourceGuard=sourceGuard;this.streamingSource=source;
            this.scannedAt=evidence.scannedAt();this.scanState=evidence.state();
        }
        public Proof proof(){return proof;}
        public String contentType(){return contentType;}
        public boolean integrityRepair(){return integrityRepair;}
        public boolean projectIntake(){return projectIntake;}
        /** Permits idempotent re-verification, never publication with a different current checksum. */
        public boolean allowsInSync(){return integrityRepair || projectIntake;}
        /** File-format execution/embedding restriction, independent of the scan state. */
        public boolean archiveOnly(){return archiveOnly;}
        public String scanState(){return scanState;}
        public Instant scannedAt(){return scannedAt;}
        private boolean available(){return !closed && (channel==null || channel.isOpen());}
        public void requireTarget(long projectId,long fileId,long bindingId,long rowVersion,long size,long mtime) {
            require(available() && this.projectId==projectId && this.fileId==fileId
                && proof.sourceBindingId()==bindingId && proof.sourceRowVersion()==rowVersion
                && proof.sizeBytes()==size && proof.sourceMtimeMillis()==mtime,"STORAGE_CONTENT_SOURCE_CHANGED");
        }
        public void requireCurrentSource(){require(available(),"STORAGE_CONTENT_SOURCE_CHANGED");sourceGuard.run();}
        public synchronized InputStream openUploadStream() throws IOException {
            require(available() && !opened,"STORAGE_CONTENT_SOURCE_CHANGED");
            opened=true;
            if(streamingSource!=null) {
                streamingInput=new IntegrityInputStream(streamingSource.open(),proof);
                return streamingInput;
            }
            channel.position(0);
            return new FilterInputStream(Channels.newInputStream(channel)) {
                @Override public void close() { /* The verified-content scope owns the descriptor. */ }
            };
        }
        @Override public synchronized void close() throws IOException {
            if(closed)return;
            closed=true;
            try {if(channel!=null)channel.close();else if(streamingInput!=null)streamingInput.close();}
            finally {if(streamingSource!=null)LARGE_INTAKE_SLOT.release();}
        }
    }

    @FunctionalInterface private interface StreamSource {InputStream open() throws IOException;}

    /** The SDK may stop at the declared length without an extra EOF read. Close still verifies EOF and SHA. */
    private static final class IntegrityInputStream extends FilterInputStream {
        private final Proof proof;
        private final MessageDigest digest;
        private long count;
        private boolean complete;
        private boolean closed;
        IntegrityInputStream(InputStream source,Proof proof) throws IOException {
            super(source);this.proof=proof;
            try {digest=MessageDigest.getInstance("SHA-256");}
            catch(java.security.NoSuchAlgorithmException failure){source.close();throw new IOException("NAS_CONTENT_HASH_UNAVAILABLE");}
        }
        @Override public int read() throws IOException {
            int value=in.read();if(value>=0){digest.update((byte)value);count++;checkCount();}else verifyComplete();return value;
        }
        @Override public int read(byte[] bytes,int offset,int length) throws IOException {
            int read=in.read(bytes,offset,length);
            if(read>0){digest.update(bytes,offset,read);count=Math.addExact(count,read);checkCount();}
            else if(read<0)verifyComplete();
            return read;
        }
        @Override public long skip(long bytes){return 0;}
        @Override public boolean markSupported(){return false;}
        @Override public synchronized void reset() throws IOException {throw new IOException("NAS_CONTENT_REPLAY_NOT_ALLOWED");}
        private void checkCount() throws IOException {
            if(count>proof.sizeBytes())throw new IOException("NAS_CONTENT_SIZE_CHANGED");
            if(count==proof.sizeBytes() && !complete) {
                if(in.read()!=-1)throw new IOException("NAS_CONTENT_SIZE_CHANGED");
                verifyComplete();
            }
        }
        private void verifyComplete() throws IOException {
            if(complete)return;
            if(count!=proof.sizeBytes() || !proof.checksum().equals(HexFormat.of().formatHex(digest.digest())))
                throw new IOException("NAS_CONTENT_CHANGED");
            complete=true;
        }
        @Override public void close() throws IOException {
            if(closed)return;
            closed=true;
            try {
                if(count!=proof.sizeBytes())throw new IOException("NAS_CONTENT_UPLOAD_INCOMPLETE");
                if(!complete) {if(in.read()!=-1)throw new IOException("NAS_CONTENT_SIZE_CHANGED");verifyComplete();}
            } finally {in.close();}
        }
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

    /** Only files outside even best-effort scanner coverage may take the immediate, attachment-only path. */
    public boolean supportsImmediateAttachment(long size) {
        long coverage=intakeScanner==null?0:Math.max(intakeScanner.qualifiedMaxBytes(),intakeScanner.attemptMaxBytes());
        return size>Math.max(MAX_BYTES,coverage) && size<=intakeMaximumBytes;
    }

    /** Caller supplies inventory selected by file ID, never a client path. Native open verifies every descriptor. */
    public NasPinnedAttachment prepareImmediateAttachment(AdmittedRoot admitted,Entry entry,String expectedChecksum) {
        require(supportsImmediateAttachment(entry.sizeBytes()),"STORAGE_CONTENT_SCAN_COVERAGE_EXCEEDED");
        try {
            Path root=admitted.root(), file=root.resolve(entry.relativePath());
            var frozen=FrozenIntakeBinding.capture(admitted,entry,root,file);
            var store=Files.getFileStore(root);
            SameContentReadRepairVerifier.requireTrustedMount(store.name(),store.type(),storeDigest,allowLocal);
            return new NasPinnedAttachment(entry.sizeBytes(),expectedChecksum,
                ()->openSource(root,file,entry.sizeBytes(),entry.modifiedAt().toEpochMilli(),intakeMaximumBytes,true,frozen),
                ()->frozen.requireCurrent(root,file));
        } catch(BusinessException failure) { throw failure; }
        catch(Exception failure) { throw unavailable(); }
    }

}
