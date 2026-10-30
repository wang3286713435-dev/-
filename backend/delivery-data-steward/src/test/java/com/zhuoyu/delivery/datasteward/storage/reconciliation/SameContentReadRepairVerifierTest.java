package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner.ScanResult;
import com.zhuoyu.delivery.datasteward.stagedupload.ResumableUploadContentSafetyScanner;
import io.minio.GetObjectResponse;
import io.minio.MinioClient;
import io.minio.StatObjectResponse;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import okhttp3.Headers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SameContentReadRepairVerifierTest {

    @TempDir Path root;

    @Test
    void networkFilesystemTypeAloneCannotAuthorizeAnUnexpectedNasShare() {
        assertThatThrownBy(() -> SameContentReadRepairVerifier.requireTrustedMount(
            "wrong-server/share", "smbfs", "a".repeat(64), false))
            .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
    }

    @Test
    void sameInodeSameSizeOverwriteWithRestoredMtimeDuringObjectReadInvalidatesTheProof() throws Exception {
        root = root.toRealPath();
        byte[] content = "original".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Path file = Files.write(root.resolve("changing.txt"), content);
        var modifiedAt = Files.getLastModifiedTime(file);
        var state = SameContentReadRepairPolicyTest.snapshot();
        state.put("mapping_root", root.toString());
        state.put("source_locator", file.toString());
        state.put("source_mtime", Long.toString(modifiedAt.toMillis()));
        state.put("revision_size", Integer.toString(content.length));
        state.put("source_size", Integer.toString(content.length));
        state.put("revision_checksum", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content)));
        state.put("file_name", "changing.txt");
        state.put("target_bucket", "isolated-repair");
        state.put("target_key", "fixture");
        state.put("target_etag", "fixture-etag");
        MinioClient minio = mock(MinioClient.class);
        Headers headers = new Headers.Builder().add("Content-Length", Integer.toString(content.length))
            .add("ETag", "fixture-etag").add("Last-Modified", "Fri, 30 Oct 2026 00:00:00 GMT").build();
        when(minio.statObject(any())).thenReturn(new StatObjectResponse(headers, "isolated-repair", null, "fixture"));
        when(minio.getObject(any())).thenAnswer(call -> {
            Files.write(file, "modified".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            Files.setLastModifiedTime(file, modifiedAt);
            return new GetObjectResponse(headers, "isolated-repair", null, "fixture", new ByteArrayInputStream(content));
        });
        var verifier = new SameContentReadRepairVerifier(minio, (input, name, type, size) -> {
            input.transferTo(java.io.OutputStream.nullOutputStream());
            return ScanResult.safe();
        }, true, PinnedNasSourceReaderTest.reader());

        assertThatThrownBy(() -> verifier.verify(state))
            .isInstanceOfSatisfying(com.zhuoyu.delivery.shared.exception.BusinessException.class,
                error -> assertThat(error.getCode()).isEqualTo("READ_REPAIR_SOURCE_CONTENT_MISMATCH"));
    }

    @Test
    void provesAllSourceAndObjectBytesIncludingAChineseObjectKeyWithoutWritingEither() throws Exception {
        root = root.toRealPath();
        byte[] content = "isolated same-content fixture".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Path file = Files.write(root.resolve("source.txt"), content);
        String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        var state = SameContentReadRepairPolicyTest.snapshot();
        state.put("mapping_root", root.toString());
        state.put("source_locator", file.toString());
        state.put("source_mtime", Long.toString(Files.getLastModifiedTime(file).toMillis()));
        state.put("revision_size", Integer.toString(content.length));
        state.put("source_size", Integer.toString(content.length));
        state.put("revision_checksum", checksum);
        state.put("file_name", "source.txt");
        state.put("target_bucket", "isolated-repair");
        state.put("target_key", "中文/fixture");
        state.put("target_etag", "fixture-etag");
        state.put("target_physical_version", "");
        MinioClient minio = mock(MinioClient.class);
        Headers headers = new Headers.Builder().add("Content-Length", Integer.toString(content.length))
            .add("ETag", "fixture-etag").add("Last-Modified", "Fri, 30 Oct 2026 00:00:00 GMT").build();
        when(minio.statObject(any())).thenReturn(new StatObjectResponse(headers, "isolated-repair", null, "中文/fixture"));
        when(minio.getObject(any())).thenReturn(new GetObjectResponse(headers, "isolated-repair", null,
            "中文/fixture", new ByteArrayInputStream(content)));
        ResumableUploadContentSafetyScanner scanner = (input, name, type, size) -> {
            input.transferTo(java.io.OutputStream.nullOutputStream());
            return ScanResult.safe();
        };
        var verifier = new SameContentReadRepairVerifier(minio, scanner, true, PinnedNasSourceReaderTest.reader());

        var proof = verifier.verify(state);

        assertThat(proof.checksum()).isEqualTo(checksum);
        assertThat(proof.sizeBytes()).isEqualTo(content.length);
        assertThat(proof.sourceIdentity()).hasSize(64);
        assertThat(proof.objectIdentity()).hasSize(64);
        assertThat(Files.readAllBytes(file)).isEqualTo(content);
    }
}
