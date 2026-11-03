package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;
import com.zhuoyu.delivery.datasteward.storage.*;
import io.minio.*;
import io.minio.messages.VersioningConfiguration;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/** SDK-only fixture. Requires an independently owned disposable daemon/container boundary. */
@EnabledIfEnvironmentVariable(named="NAS_COPY_SDK_REAL", matches="true")
class NasCopyCleanupMinioRealSdkTest {
    @Test @Timeout(60)
    void exactDeletionPreservesNewVersionForChineseAndEmptyObjects() throws Exception {
        String endpoint=System.getenv("NAS_COPY_SDK_ENDPOINT");
        String bucket=System.getenv("NAS_COPY_SDK_BUCKET");
        assertThat(endpoint).matches("http://127\\.0\\.0\\.1:[0-9]+");
        assertThat(bucket).matches("sdk-cleanup-[a-f0-9]{12}");
        var storage=new StorageProperties();
        var config=storage.getMinio();
        config.setEnabled(true); config.setEndpoint(endpoint);
        config.setAccessKey(System.getenv("NAS_COPY_SDK_ACCESS"));
        config.setSecretKey(System.getenv("NAS_COPY_SDK_SECRET"));
        config.setDefaultBucket(bucket);
        var props=new NasCopyCleanupProperties();props.setEnabled(true);
        props.setAllowedBuckets(Set.of(bucket));props.setIoTimeoutMs(5000);
        var service=new StorageService(storage,mock(NamedParameterJdbcTemplate.class));
        var adapter=new NasCopyCleanupMinioAdapter(storage,props,service,
            new com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate(
                com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate.Mode.OPEN));
        try(var fixture=MinioClient.builder().endpoint(endpoint).credentials(config.getAccessKey(),config.getSecretKey()).build()) {
            fixture.setTimeout(5000,5000,5000);
            fixture.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
            fixture.setBucketVersioning(SetBucketVersioningArgs.builder().bucket(bucket)
                .config(new VersioningConfiguration(VersioningConfiguration.Status.ENABLED,null)).build());
            int ordinal=0;
            for(byte[] old: new byte[][] {"旧版本".getBytes(StandardCharsets.UTF_8), new byte[0]}) {
                String key="目录/文件-"+(++ordinal)+".bin";
                var first=fixture.putObject(PutObjectArgs.builder().bucket(bucket).object(key)
                    .stream(new ByteArrayInputStream(old),old.length,-1).build());
                byte[] newer="new-version-survives".getBytes(StandardCharsets.UTF_8);
                var second=fixture.putObject(PutObjectArgs.builder().bucket(bucket).object(key)
                    .stream(new ByteArrayInputStream(newer),newer.length,-1).build());
                assertThat(first.versionId()).isNotBlank().isNotEqualTo(second.versionId());
                var target=new NasCopyCleanupObjectPort.Target(ordinal,"MINIO",bucket,key,first.versionId(),first.etag(),
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(old)),old.length);
                assertThat(adapter.inspect(target).state()).isEqualTo(NasCopyCleanupObjectPort.State.PRESENT_EXACT);
                adapter.deleteExact(target,NasCopyCleanupMinioAdapterTest.permit(target,()->{}));
                assertThat(adapter.inspect(target).state()).isEqualTo(NasCopyCleanupObjectPort.State.ABSENT_EXACT);
                try(var retained=fixture.getObject(GetObjectArgs.builder().bucket(bucket).object(key).versionId(second.versionId()).build())) {
                    assertThat(retained.readAllBytes()).isEqualTo(newer);
                }
                var latest=fixture.statObject(StatObjectArgs.builder().bucket(bucket).object(key).build());
                assertThat(latest.versionId()).isEqualTo(second.versionId());
                System.out.println("SDK_EVIDENCE case="+ordinal+" oldBytes="+old.length+" oldExactAbsent=true newExactContentVerified=true latestVersionUnchanged=true");
            }
        }
    }
}
