package com.zhuoyu.delivery.datasteward.storage.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.FileAssetResponse;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldContentSafetyScanner;
import com.zhuoyu.delivery.datasteward.fieldupload.FieldUploadScannerProperties;
import com.zhuoyu.delivery.datasteward.nas.intake.content.NasIntakeClamAvScanner;
import com.zhuoyu.delivery.datasteward.storage.StorageProperties;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import io.minio.*;
import java.io.OutputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

/** Real pinned filesystem and MinIO I/O; the canonical ledger is deliberately a synthetic test double. */
@EnabledIfEnvironmentVariable(named="NAS_LARGE_TEST_MINIO_URL",matches="http://127\\.0\\.0\\.1:[0-9]+")
class NasLargeFileStreamingIntegrationTest {
    @TempDir Path temporary;

    @Test void boundedHeapMultipartFullShaAndRangeUseNoWholeFileReplay() throws Exception {
        String endpoint=System.getenv("NAS_LARGE_TEST_MINIO_URL");
        int port=URI.create(endpoint).getPort();
        assertThat(port).isGreaterThan(1024).isNotIn(9000,59475);
        String access=System.getenv("NAS_LARGE_TEST_MINIO_USER");
        String secret=System.getenv("NAS_LARGE_TEST_MINIO_PASSWORD");
        assertThat(access).isNotBlank();assertThat(secret).isNotBlank();
        String bucket="nas-large-main-"+UUID.randomUUID().toString().replace("-","");
        long size=Long.parseLong(System.getenv().getOrDefault("NAS_LARGE_TEST_BYTES","268435457"));
        assertThat(size).isBetween(100L*1024*1024+1,3L*1024*1024*1024);
        Path root=temporary.toRealPath(),file=root.resolve("large-internal-fixture.bin");
        try(var output=FileChannel.open(file,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE)) {
            output.write(ByteBuffer.wrap(new byte[]{0,1,2,3}));
            output.position(size-1);output.write(ByteBuffer.wrap(new byte[]{7}));
        }
        long stamp=Files.getLastModifiedTime(file).toMillis();
        var jdbc=mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(anyString(),any(SqlParameterSource.class))).thenReturn(List.of(Map.of(
            "id",71L,"row_version",4L,"source_locator",file.toString(),"nas_path",root.toString(),
            "size_bytes",size,"source_mtime_millis",stamp,"content_state","NEW_CONTENT_READY")));
        when(jdbc.queryForObject(anyString(),any(SqlParameterSource.class),any(Class.class))).thenReturn(0);
        when(jdbc.query(anyString(),any(SqlParameterSource.class),any(RowMapper.class))).thenAnswer(call->{
            if(!((String)call.getArgument(0)).contains("FROM data_file_source_bindings binding"))return List.of();
            ResultSet row=mock(ResultSet.class);
            when(row.getLong("id")).thenReturn(71L);when(row.getLong("row_version")).thenReturn(4L);
            when(row.getString("source_locator")).thenReturn(file.toString());
            when(row.getString("source_path_digest")).thenReturn("a".repeat(64));
            when(row.getLong("size_bytes")).thenReturn(size);when(row.getLong("source_mtime_millis")).thenReturn(stamp);
            when(row.getString("source_state")).thenReturn("SOURCE_ACTIVE");
            when(row.getString("authority_mode")).thenReturn("NAS_SOURCE");
            when(row.getString("content_state")).thenReturn("NEW_CONTENT_READY");
            when(row.getInt("stable_observation_count")).thenReturn(2);
            return List.of(((RowMapper<?>)call.getArgument(2)).mapRow(row,0));
        });
        var scanner=mock(FieldContentSafetyScanner.class);
        var scanProperties=new FieldUploadScannerProperties();scanProperties.setScannerMode("CLAMAV");
        scanProperties.setTemporaryDirectory(root.resolve("must-not-exist"));
        Path helper=Path.of("../../scripts/ops/native/nas-objectification-pinned-read.py").toRealPath();
        Path python=Path.of("/usr/bin/python3").toRealPath();
        var verifier=new NasGenerationContentSafetyVerifier(jdbc,scanner,scanProperties,new ObjectMapper(),
            helper.toString(),sha(Files.readAllBytes(helper)),python.toString(),sha(Files.readAllBytes(python)),"",true);
        var intakeScanner=mock(NasIntakeClamAvScanner.class);
        when(intakeScanner.qualifiedMaxBytes()).thenReturn(100L*1024*1024);
        verifier.configureIntakeScanner(intakeScanner);
        var properties=new StorageProperties();var minio=new StorageProperties.ObjectStorageProvider();
        minio.setEnabled(true);minio.setEndpoint(endpoint);minio.setAccessKey(access);minio.setSecretKey(secret);
        minio.setDefaultBucket(bucket);properties.setMinio(minio);
        var service=new StorageService(properties,jdbc);
        var asset=mock(FileAssetResponse.class);
        when(asset.fileId()).thenReturn(91L);when(asset.projectId()).thenReturn(512L);
        when(asset.fileName()).thenReturn("large-internal-fixture.bin");
        var client=MinioClient.builder().endpoint(endpoint).credentials(access,secret).build();
        client.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
        try {
            try(var content=verifier.prepareForIntake(512,91)) {
                assertThat(content.scanState()).isEqualTo("NOT_SCANNED");assertThat(content.scannedAt()).isNull();
                var mirror=service.mirrorNasFileToObject(asset,"MINIO",content);
                content.proof().requireSameMirror(mirror);
                assertThat(mirror.sizeBytes()).isEqualTo(size);
                assertThat(Files.exists(scanProperties.getTemporaryDirectory())).isFalse();
                var stat=client.statObject(StatObjectArgs.builder().bucket(bucket).object(mirror.objectKey()).build());
                assertThat(stat.size()).isEqualTo(size);
                try(var range=client.getObject(GetObjectArgs.builder().bucket(bucket).object(mirror.objectKey()).offset(0L).length(1024L).build())) {
                    assertThat(range.headers().get("Content-Range")).isEqualTo("bytes 0-1023/"+size);
                    assertThat(range.transferTo(OutputStream.nullOutputStream())).isEqualTo(1024);
                }
                System.out.println("NAS_LARGE_STREAMING_PASS bytes="+size+" scan=NOT_SCANNED localReplayBytes=0 range=206");
            }
            verifyNoInteractions(scanner);verify(intakeScanner,never()).scan(any(),any(),any(),any());
        } finally {
            for(var item:client.listObjects(ListObjectsArgs.builder().bucket(bucket).recursive(true).build()))
                client.removeObject(RemoveObjectArgs.builder().bucket(bucket).object(item.get().objectName()).build());
            client.removeBucket(RemoveBucketArgs.builder().bucket(bucket).build());
        }
    }

    private static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
