package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static com.zhuoyu.delivery.datasteward.storage.reconciliation.SameContentReadRepairPolicy.number;
import static com.zhuoyu.delivery.datasteward.storage.reconciliation.SameContentReadRepairPolicy.require;

import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner.Decision;
import com.zhuoyu.delivery.datasteward.stagedupload.ResumableUploadContentSafetyScanner;
import com.zhuoyu.delivery.datasteward.storage.StorageProperties;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import io.minio.GetObjectArgs;
import io.minio.MinioClient;
import io.minio.StatObjectArgs;
import io.minio.StatObjectResponse;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Read-only full-byte proof. It never invokes objectification, PUT, DELETE or repair-state writes. */
@Component
class SameContentReadRepairVerifier {

    private volatile MinioClient minio;
    private final StorageProperties storageProperties;
    private final ResumableUploadContentSafetyScanner scanner;
    private final boolean allowLocalTestFilesystem;
    private final String expectedNasStoreDigest;
    private final PinnedNasSourceReader sourceReader;

    @Autowired
    SameContentReadRepairVerifier(StorageProperties properties, ResumableUploadContentSafetyScanner scanner,
        PinnedNasSourceReader sourceReader,
        @Value("${delivery.storage.governance.allow-local-test-filesystem:false}") boolean allowLocal,
        @Value("${delivery.storage.governance.expected-nas-store-digest:}") String expectedStoreDigest) {
        this.storageProperties = properties;
        this.scanner = scanner;
        this.allowLocalTestFilesystem = allowLocal;
        this.expectedNasStoreDigest = expectedStoreDigest;
        this.sourceReader = sourceReader;
    }

    SameContentReadRepairVerifier(MinioClient minio, ResumableUploadContentSafetyScanner scanner, boolean allowLocal,
                                  PinnedNasSourceReader sourceReader) {
        this.storageProperties = null;
        this.minio = minio;
        this.scanner = scanner;
        this.allowLocalTestFilesystem = allowLocal;
        this.expectedNasStoreDigest = "";
        this.sourceReader = sourceReader;
    }

    Proof verify(Map<String, String> state) {
        long expectedSize = number(state, "revision_size");
        require(expectedSize > 0 && expectedSize <= SameContentReadRepairPolicy.MAX_BYTES,
            "READ_REPAIR_SIZE_NOT_SUPPORTED");
        String expectedHash = SameContentReadRepairPolicy.checksum(state.get("revision_checksum"));
        require(expectedHash.matches("[0-9a-f]{64}"), "READ_REPAIR_CHECKSUM_REQUIRED");
        try {
            MinioClient client = client();
            Source source = source(state);
            try (var input = new HashedInput(sourceReader.open(source.root(), source.path(), expectedSize,
                number(state, "source_mtime")), expectedSize)) {
                var result = scanner.scan(input, state.get("file_name"), "application/octet-stream", expectedSize);
                require(result != null && result.decision() == Decision.SAFE, "READ_REPAIR_SAFETY_NOT_VERIFIED");
                require(input.count == expectedSize && expectedHash.equals(input.checksum()),
                    "READ_REPAIR_SOURCE_CONTENT_MISMATCH");
            }
            StatObjectResponse before = stat(state);
            requireObject(state, before);
            GetObjectArgs.Builder get = GetObjectArgs.builder().bucket(state.get("target_bucket"))
                .object(state.get("target_key")).extraHeaders(Map.of("If-Match", before.etag()));
            String version = nonBlank(state.get("target_physical_version"));
            if (version != null) get.versionId(version);
            try (var input = new HashedInput(client.getObject(get.build()), expectedSize)) {
                input.transferTo(java.io.OutputStream.nullOutputStream());
                require(input.count == expectedSize && expectedHash.equals(input.checksum()),
                    "READ_REPAIR_OBJECT_CONTENT_MISMATCH");
            }
            Proof proof = new Proof(expectedHash, expectedSize, source.identity(), objectIdentity(state, before), Instant.now());
            recheck(state, proof);
            return new Proof(expectedHash, expectedSize, proof.sourceIdentity(), proof.objectIdentity(), Instant.now());
        } catch (BusinessException exception) {
            throw exception;
        } catch (Exception exception) {
            throw SameContentReadRepairPolicy.rejected("READ_REPAIR_BYTES_UNAVAILABLE");
        }
    }

    void recheck(Map<String, String> state, Proof proof) {
        try {
            Source before = source(state);
            require(proof != null && proof.sourceIdentity().equals(before.identity()),
                "READ_REPAIR_SOURCE_CHANGED");
            StatObjectResponse actual = stat(state);
            requireObject(state, actual);
            require(proof.objectIdentity().equals(objectIdentity(state, actual)), "READ_REPAIR_OBJECT_CHANGED");
            // This is an explicit observation watermark, not an atomic SMB snapshot or a source-state update.
            try (var input = new HashedInput(sourceReader.open(before.root(), before.path(), proof.sizeBytes(),
                number(state, "source_mtime")), proof.sizeBytes())) {
                input.transferTo(java.io.OutputStream.nullOutputStream());
                require(input.count == proof.sizeBytes() && proof.checksum().equals(input.checksum()),
                    "READ_REPAIR_SOURCE_CONTENT_MISMATCH");
            }
            require(proof.sourceIdentity().equals(source(state).identity()), "READ_REPAIR_SOURCE_CHANGED");
        } catch (BusinessException exception) {
            throw exception;
        } catch (Exception exception) {
            throw SameContentReadRepairPolicy.rejected("READ_REPAIR_BYTES_UNAVAILABLE");
        }
    }

    private Source source(Map<String, String> state) throws IOException {
        Path root = Path.of(state.get("mapping_root")).toAbsolutePath().normalize();
        Path file = Path.of(state.get("source_locator")).toAbsolutePath().normalize();
        require(file.startsWith(root) && !file.equals(root), "READ_REPAIR_SOURCE_OUTSIDE_MAPPING");
        for (Path current = root; current != null; current = current.getParent()) {
            require(!Files.isSymbolicLink(current), "READ_REPAIR_SOURCE_SYMLINK");
        }
        Path current = root;
        for (Path segment : root.relativize(file)) {
            current = current.resolve(segment);
            require(!Files.isSymbolicLink(current), "READ_REPAIR_SOURCE_SYMLINK");
        }
        require(root.toRealPath().equals(root) && file.toRealPath().equals(file), "READ_REPAIR_SOURCE_CHANGED");
        var store = Files.getFileStore(root);
        requireTrustedMount(store.name(), store.type(), expectedNasStoreDigest, allowLocalTestFilesystem);
        var rootAttributes = Files.readAttributes(root, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        var attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        require(rootAttributes.isDirectory() && rootAttributes.fileKey() != null
            && attributes.isRegularFile() && attributes.fileKey() != null,
            "READ_REPAIR_SOURCE_IDENTITY_UNAVAILABLE");
        require(attributes.size() == number(state, "source_size")
            && attributes.lastModifiedTime().toMillis() == number(state, "source_mtime"),
            "READ_REPAIR_SOURCE_CHANGED");
        return new Source(root, file, digest(store.name() + "\n" + store.type() + "\n" + rootAttributes.fileKey()
            + "\n" + attributes.fileKey() + "\n" + attributes.size() + "\n" + attributes.lastModifiedTime()));
    }

    private StatObjectResponse stat(Map<String, String> state) throws Exception {
        StatObjectArgs.Builder args = StatObjectArgs.builder().bucket(state.get("target_bucket"))
            .object(state.get("target_key"));
        String version = nonBlank(state.get("target_physical_version"));
        if (version != null) args.versionId(version);
        return client().statObject(args.build());
    }

    private synchronized MinioClient client() {
        if (minio != null) return minio;
        require(storageProperties != null && storageProperties.getMinio().isEnabled(), "READ_REPAIR_OBJECT_STORE_UNAVAILABLE");
        var config = storageProperties.getMinio();
        minio = MinioClient.builder().endpoint(config.getEndpoint())
            .credentials(config.getAccessKey(), config.getSecretKey())
            .httpClient(new OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS).callTimeout(60, TimeUnit.SECONDS).build()).build();
        return minio;
    }

    private static void requireObject(Map<String, String> state, StatObjectResponse stat) {
        require(stat.size() == number(state, "revision_size")
            && Objects.equals(unquote(stat.etag()), unquote(state.get("target_etag")))
            && (nonBlank(state.get("target_physical_version")) == null
                || Objects.equals(state.get("target_physical_version"), stat.versionId())), "READ_REPAIR_OBJECT_CHANGED");
    }

    private static String objectIdentity(Map<String, String> state, StatObjectResponse stat) {
        return digest(state.get("target_bucket") + "\n" + state.get("target_key") + "\n"
            + stat.versionId() + "\n" + stat.etag() + "\n" + stat.size());
    }

    static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    static void requireTrustedMount(String name, String type, String expectedDigest, boolean allowLocal) {
        require(allowLocal || (Set.of("smbfs", "cifs", "nfs", "nfs4")
            .contains(type.toLowerCase(java.util.Locale.ROOT))
            && expectedDigest != null && expectedDigest.matches("[0-9a-f]{64}")
            && expectedDigest.equals(digest(name + "\n" + type))), "READ_REPAIR_NAS_MOUNT_UNVERIFIED");
    }

    private static String nonBlank(String value) { return value == null || value.isBlank() ? null : value; }
    private static String unquote(String value) { return value == null ? null : value.replace("\"", ""); }

    record Proof(String checksum, long sizeBytes, String sourceIdentity, String objectIdentity, Instant observedAt) { }
    private record Source(Path root, Path path, String identity) { }

    private static final class HashedInput extends FilterInputStream {
        private final MessageDigest digest;
        private final long limit;
        private long count;

        HashedInput(InputStream input, long limit) throws java.security.NoSuchAlgorithmException {
            super(input);
            this.limit = limit;
            this.digest = MessageDigest.getInstance("SHA-256");
        }
        @Override public int read() throws IOException {
            int value = in.read();
            if (value >= 0) { digest.update((byte) value); check(1); }
            return value;
        }
        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
            int read = in.read(bytes, offset, (int) Math.min(length, Math.max(1, limit - count + 1)));
            if (read > 0) { digest.update(bytes, offset, read); check(read); }
            return read;
        }
        private void check(long read) { count += read; require(count <= limit, "READ_REPAIR_BYTES_EXCEED_SNAPSHOT"); }
        String checksum() { return HexFormat.of().formatHex(digest.digest()); }
    }
}
