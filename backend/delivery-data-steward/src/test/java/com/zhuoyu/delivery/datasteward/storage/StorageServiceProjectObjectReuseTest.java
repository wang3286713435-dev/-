package com.zhuoyu.delivery.datasteward.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;

import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileAssetResponse;
import io.minio.GetObjectResponse;
import io.minio.MinioClient;
import io.minio.StatObjectResponse;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.util.HexFormat;
import java.util.List;
import okhttp3.Headers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

class StorageServiceProjectObjectReuseTest {

    @TempDir
    Path tempDir;

    @Test
    void anUnverifiedMirrorFailsBeforeProviderOrSourceLookup() {
        var jdbc=mock(NamedParameterJdbcTemplate.class);
        var service=new StorageService(new StorageProperties(),jdbc);
        var file=mock(FileAssetResponse.class);
        assertThatThrownBy(()->service.mirrorNasFileToObject(file,"MINIO"))
            .isInstanceOfSatisfying(com.zhuoyu.delivery.shared.exception.BusinessException.class,
                failure->assertThat(failure.getCode()).isEqualTo("STORAGE_CONTENT_SCANNER_UNAVAILABLE"));
        verifyNoInteractions(jdbc,file);
    }

    @Test
    void recoveryDoesNotOverwriteOrDeleteAnExistingUnverifiedObject() throws Exception {
        Path source=tempDir.resolve("current.bin");Files.writeString(source,"scanned isolated bytes");
        long size=Files.size(source),mtime=Files.getLastModifiedTime(source).toMillis();
        var properties=new StorageProperties();var config=new StorageProperties.ObjectStorageProvider();
        config.setEnabled(true);config.setEndpoint("http://127.0.0.1:1");config.setAccessKey("isolated-test");
        config.setSecretKey("isolated-test-secret");config.setDefaultBucket("isolated");properties.setMinio(config);
        var jdbc=mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(anyString(),any(SqlParameterSource.class),any(RowMapper.class))).thenAnswer(call->{
            String sql=call.getArgument(0);RowMapper<?> mapper=call.getArgument(2);
            return sql.contains("FROM data_file_source_bindings binding")
                ?List.of(mapper.mapRow(sourceBinding(source,mtime,size),0)):List.of();
        });
        var client=mock(MinioClient.class);when(client.bucketExists(any())).thenReturn(true);
        var headers=new Headers.Builder().add("Content-Length",String.valueOf(size+1)).add("ETag","existing")
            .add("Last-Modified","Sat, 25 Jul 2026 03:00:00 GMT").build();
        when(client.statObject(any())).thenReturn(new StatObjectResponse(headers,"isolated",null,"existing"));
        var service=new StorageService(properties,jdbc){
            @Override MinioClient minioClient(StorageProperties.ObjectStorageProvider ignored){return client;}
        };
        var content=mock(com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier.VerifiedContent.class);
        var proof=new com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier.Proof(
            71,4,size,mtime,"a".repeat(64),java.time.Instant.now());
        when(content.proof()).thenReturn(proof);when(content.contentType()).thenReturn("application/octet-stream");
        when(content.openUploadStream()).thenAnswer(call->Files.newInputStream(source));
        var file=mock(FileAssetResponse.class);when(file.fileId()).thenReturn(91L);when(file.projectId()).thenReturn(11L);
        when(file.fileName()).thenReturn("current.bin");
        assertThatThrownBy(()->service.mirrorNasFileToObject(file,"MINIO",content))
            .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class);
        verify(client,never()).putObject(any());verify(client,never()).removeObject(any());
    }

    @Test
    void sameProjectFullShaObjectIsReusedWithoutUploadOrDelete() throws Exception {
        reuseObject("NEW_CONTENT_READY",false);
    }

    @Test
    void anExplicitRepairProofCanReuseTheExactInSyncContent() throws Exception {
        reuseObject("IN_SYNC",true);
    }

    @Test
    void ordinaryProofCannotEnableInSyncRepair() throws Exception {
        reuseObject("IN_SYNC",false);
    }

    @Test
    void repairProofCannotReplaceDifferentLedgerContent() throws Exception {
        reuseObject("IN_SYNC",true,false);
    }

    private void reuseObject(String sourceState,boolean integrityRepair) throws Exception {
        reuseObject(sourceState,integrityRepair,true);
    }

    @Test
    void retiredReuseAndStableKeysAreReplacedBeforeAnyObjectIo() throws Exception {
        reuseObject("NEW_CONTENT_READY", false, true, RetirementCase.CANDIDATE);
    }

    enum RetirementCase { NONE, CANDIDATE, STABLE_UPLOAD, UNAVAILABLE }

    @Test void retiredStableKeyIsReplacedBeforeProbeAndPut() throws Exception {
        reuseObject("NEW_CONTENT_READY", false, true, RetirementCase.STABLE_UPLOAD);
    }

    @Test void unavailableRetirementHistoryStopsBeforeObjectIo() throws Exception {
        reuseObject("NEW_CONTENT_READY", false, true, RetirementCase.UNAVAILABLE);
    }

    private void reuseObject(String sourceState,boolean integrityRepair,boolean matchingLedger) throws Exception {
        reuseObject(sourceState, integrityRepair, matchingLedger, RetirementCase.NONE);
    }

    private void reuseObject(String sourceState,boolean integrityRepair,boolean matchingLedger,RetirementCase retirement) throws Exception {
        boolean retired = retirement != RetirementCase.NONE;
        byte[] content = "same-object-bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Path source = tempDir.resolve("independent-copy.rvt");
        Files.write(source, content);
        long mtime = Files.getLastModifiedTime(source).toMillis();
        String checksum = HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(content));

        StorageProperties properties = new StorageProperties();
        StorageProperties.ObjectStorageProvider minio =
            new StorageProperties.ObjectStorageProvider();
        minio.setEnabled(true);
        minio.setEndpoint("http://127.0.0.1:1");
        minio.setAccessKey("isolated-test");
        minio.setSecretKey("isolated-test-secret");
        minio.setDefaultBucket("isolated");
        properties.setMinio(minio);

        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        ArgumentCaptor<String> querySql = ArgumentCaptor.forClass(String.class);
        when(jdbcTemplate.query(
            querySql.capture(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            RowMapper<?> mapper = invocation.getArgument(2);
            if (sql.contains("FROM data_file_source_bindings binding")) {
                var binding=sourceBinding(source,mtime,content.length);
                when(binding.getString("content_state")).thenReturn(sourceState);
                return List.of(mapper.mapRow(binding,0));
            }
            if (sql.contains("SELECT DISTINCT object.id")) {
                if (retirement == RetirementCase.STABLE_UPLOAD) return List.of();
                return List.of(mapper.mapRow(reusableObject(), 0));
            }
            return List.of();
        });
        when(jdbcTemplate.queryForObject(
            anyString(), any(SqlParameterSource.class), any(Class.class)))
            .thenReturn(0);

        MinioClient client = mock(MinioClient.class);
        Headers headers = new Headers.Builder()
            .add("Content-Length", String.valueOf(content.length))
            .add("ETag", "reuse-etag")
            .add("Last-Modified", "Sat, 25 Jul 2026 03:00:00 GMT")
            .add("Content-Type", "application/octet-stream")
            .build();
        when(client.statObject(any())).thenReturn(
            new StatObjectResponse(headers, "isolated", null, "reused/object"));
        when(client.getObject(any())).thenAnswer(invocation ->
            new GetObjectResponse(
                headers,
                "isolated",
                null,
                "reused/object",
                new ByteArrayInputStream(content)));

        StorageService service = new StorageService(properties, jdbcTemplate) {
            @Override
            MinioClient minioClient(StorageProperties.ObjectStorageProvider config) {
                return client;
            }
        };
        if (retired) {
            service.setNasCopyCleanupKeyRetirementPort((provider,bucket,key) -> {
                if (retirement == RetirementCase.UNAVAILABLE) throw new IllegalStateException("retirement lookup unavailable");
                return key.equals("reused/object") || key.startsWith("projects/");
            });
            when(client.bucketExists(any())).thenReturn(true);
            var probes=new java.util.concurrent.atomic.AtomicInteger();
            when(client.statObject(any())).thenAnswer(inv -> {
                io.minio.StatObjectArgs args = inv.getArgument(0);
                assertThat(args.object()).matches("objects/[0-9a-f]{2}/[0-9a-f]{32}");
                if (retirement == RetirementCase.STABLE_UPLOAD && probes.incrementAndGet() == 1) {
                    var response=new okhttp3.Response.Builder().request(new okhttp3.Request.Builder().url("http://127.0.0.1:1").build())
                        .protocol(okhttp3.Protocol.HTTP_1_1).code(404).message("missing").build();
                    throw new io.minio.errors.ErrorResponseException(new io.minio.messages.ErrorResponse("NoSuchKey","fixture",null,null,null,null,null),response,null);
                }
                return new StatObjectResponse(headers,"isolated",null,args.object());
            });
        }
        FileAssetResponse file = mock(FileAssetResponse.class);
        when(file.fileId()).thenReturn(91L);
        when(file.projectId()).thenReturn(11L);
        when(file.fileName()).thenReturn("independent-copy.rvt");
        when(file.checksum()).thenReturn(matchingLedger?checksum:"b".repeat(64));
        when(file.sizeBytes()).thenReturn((long)content.length);

        var verified=mock(com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier.VerifiedContent.class);
        when(verified.proof()).thenReturn(new com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier.Proof(
            71,4,content.length,mtime,checksum,java.time.Instant.now()));
        when(verified.contentType()).thenReturn("application/octet-stream");
        when(verified.integrityRepair()).thenReturn(integrityRepair);
        when(verified.allowsInSync()).thenReturn(integrityRepair);
        when(verified.openUploadStream()).thenAnswer(inv -> new ByteArrayInputStream(content));
        if (retirement == RetirementCase.UNAVAILABLE) {
            assertThatThrownBy(() -> service.mirrorNasFileToObject(file,"MINIO",verified)).isInstanceOf(IllegalStateException.class);
            verifyNoInteractions(client);
            return;
        }

        if("IN_SYNC".equals(sourceState) && (!integrityRepair || !matchingLedger)) {
            String code=integrityRepair?"STORAGE_CONTENT_SOURCE_CHANGED":"STORAGE_SOURCE_NOT_READY";
            assertThatThrownBy(()->service.mirrorNasFileToObject(file,"MINIO",verified))
                .isInstanceOfSatisfying(com.zhuoyu.delivery.shared.exception.BusinessException.class,
                    failure->assertThat(failure.getCode()).isEqualTo(code));
            verify(client,never()).getObject(any());verify(client,never()).putObject(any());
            verify(client,never()).removeObject(any());
            return;
        }

        StorageService.ObjectMirrorResult result =
            service.mirrorNasFileToObject(file, "MINIO", verified);

        assertThat(result.reusedStorageObjectId()).isEqualTo(retired ? null : 81L);
        assertThat(result.checksum()).isEqualTo(checksum);
        if (retired) {
            assertThat(result.objectKey()).matches("objects/[0-9a-f]{2}/[0-9a-f]{32}");
            var gets=ArgumentCaptor.forClass(io.minio.GetObjectArgs.class);
            verify(client,org.mockito.Mockito.atLeastOnce()).getObject(gets.capture());
            assertThat(gets.getAllValues()).allSatisfy(args -> assertThat(args.object()).isEqualTo(result.objectKey()));
        } else assertThat(result.objectKey()).isEqualTo("reused/object");
        assertThat(querySql.getAllValues()).anySatisfy(sql -> {
            assertThat(sql).contains(
                "object.last_verified_at",
                "file.project_id = :projectId",
                "foreign_file.project_id <> :projectId");
            assertThat(sql.indexOf("object.last_verified_at"))
                .isLessThan(sql.indexOf("FROM data_storage_objects"));
        });
        if (retirement == RetirementCase.STABLE_UPLOAD) {
            var put=ArgumentCaptor.forClass(io.minio.PutObjectArgs.class);
            verify(client).putObject(put.capture());
            assertThat(put.getValue().object()).isEqualTo(result.objectKey());
        } else verify(client, never()).putObject(any());
        verify(client, never()).removeObject(any());
        verify(client, never()).makeBucket(any());
    }

    private ResultSet sourceBinding(Path source, long mtime, long size) throws Exception {
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getLong("id")).thenReturn(71L);
        when(resultSet.getString("source_locator")).thenReturn(source.toString());
        when(resultSet.getString("source_path_digest")).thenReturn("a".repeat(64));
        when(resultSet.getLong("size_bytes")).thenReturn(size);
        when(resultSet.getLong("source_mtime_millis")).thenReturn(mtime);
        when(resultSet.getString("source_state")).thenReturn("SOURCE_ACTIVE");
        when(resultSet.getString("authority_mode")).thenReturn("NAS_SOURCE");
        when(resultSet.getString("content_state")).thenReturn("NEW_CONTENT_READY");
        when(resultSet.getInt("stable_observation_count")).thenReturn(2);
        when(resultSet.getLong("row_version")).thenReturn(4L);
        return resultSet;
    }

    private ResultSet reusableObject() throws Exception {
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.getLong("id")).thenReturn(81L);
        when(resultSet.getString("provider")).thenReturn("MINIO");
        when(resultSet.getString("bucket")).thenReturn("isolated");
        when(resultSet.getString("object_key")).thenReturn("reused/object");
        when(resultSet.getString("etag")).thenReturn("reuse-etag");
        when(resultSet.getString("content_type"))
            .thenReturn("application/octet-stream");
        return resultSet;
    }
}
