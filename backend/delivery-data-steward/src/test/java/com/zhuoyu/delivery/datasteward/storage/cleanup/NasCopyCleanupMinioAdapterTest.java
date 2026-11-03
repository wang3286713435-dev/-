package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;

import com.zhuoyu.delivery.datasteward.storage.*;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import io.minio.*;
import io.minio.errors.ErrorResponseException;
import io.minio.messages.*;
import java.io.*;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import okhttp3.Headers;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;

class NasCopyCleanupMinioAdapterTest {
    MinioClient client;
    StorageProperties storage;
    NasCopyCleanupProperties props;
    NasCopyCleanupMinioAdapter adapter;
    FileWorkGate gate;
    final byte[] bytes = "旧版本".getBytes(java.nio.charset.StandardCharsets.UTF_8);

    @BeforeEach void setup() throws Exception {
        gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        client = mock(MinioClient.class);
        storage = new StorageProperties();
        storage.getMinio().setEnabled(true);
        storage.getMinio().setEndpoint("http://127.0.0.1:1");
        storage.getMinio().setAccessKey("fixture");
        storage.getMinio().setSecretKey("fixture-secret");
        props = new NasCopyCleanupProperties();
        props.setEnabled(true);
        props.setAllowedBuckets(Set.of("sdk-cleanup-fixture"));
        // Package-private client creation is overridden in a test-only storage-package helper.
        adapter = new NasCopyCleanupMinioAdapter(storage, props, new CleanupTestStorageService(storage, client), gate);
        when(client.getBucketVersioning(any())).thenReturn(new VersioningConfiguration(VersioningConfiguration.Status.ENABLED, null));
        when(client.getBucketPolicy(any())).thenReturn("");
    }

    @Test void defaultsFailClosed() {
        assertThat(new NasCopyCleanupProperties().isEnabled()).isFalse();
        assertThat(new NasCopyCleanupProperties().getAllowedBuckets()).isEmpty();
        assertThat(new NasCopyCleanupProperties().getMaxObjectBytes()).isEqualTo(128L * 1024 * 1024);
        assertThat(new NasCopyCleanupProperties().getIoTimeoutMs()).isEqualTo(30000);
        props.setEnabled(false);
        assertThatThrownBy(() -> adapter.inspect(target(bytes))).hasFieldOrPropertyWithValue("code", "NAS_COPY_CLEANUP_DISABLED");
        verifyNoInteractions(client);
    }

    @Test void closedGateRejectsInspectAndDeleteBeforeClientCreation() throws Exception {
        var service = spy(new CleanupTestStorageService(storage, client));
        for (var mode : List.of(FileWorkGate.Mode.DRAINING, FileWorkGate.Mode.QUIESCENT, FileWorkGate.Mode.RECOVERY_REQUIRED)) {
            gate = new FileWorkGate(mode);
            adapter = new NasCopyCleanupMinioAdapter(storage, props, service, gate);
            var t = target(bytes);
            assertThatThrownBy(() -> adapter.inspect(t)).hasFieldOrPropertyWithValue("code", "PLATFORM_FILE_MAINTENANCE");
            assertThatThrownBy(() -> adapter.deleteExact(t, permit(t, () -> { })))
                .hasFieldOrPropertyWithValue("code", "PLATFORM_FILE_MAINTENANCE");
            verifyNoInteractions(service, client);
            assertThat(gate.snapshot().activeWork()).isZero();
        }
    }

    @Test void synchronousSdkCallsKeepTheirChildAndOperationAdmittedDuringDrain() throws Exception {
        var t = target(bytes); present(t, bytes);
        when(client.statObject(any())).thenAnswer(call -> {
            assertThat(gate.drain().mode()).isEqualTo(FileWorkGate.Mode.DRAINING);
            assertThat(gate.snapshot().activeByKind().get(FileWorkGate.Kind.CLEANUP)).isPositive();
            assertThat(gate.snapshot().activeByKind().get(FileWorkGate.Kind.SOURCE_IO)).isPositive();
            return stat(t, t.versionId(), t.etag());
        });
        assertThat(adapter.inspect(t).state()).isEqualTo(NasCopyCleanupObjectPort.State.PRESENT_EXACT);
        assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
        assertThat(gate.snapshot().activeWork()).isZero();
    }

    @Test void exactOldVersionDeleteNeverFallsBackToLatestAndPermitIsSingleUse() throws Exception {
        var target = target(bytes); present(target, bytes);
        var permit = permit(target, () -> {});
        assertThat(adapter.inspect(target).state()).isEqualTo(NasCopyCleanupObjectPort.State.PRESENT_EXACT);
        adapter.deleteExact(target, permit);
        var captor = ArgumentCaptor.forClass(RemoveObjectArgs.class);
        verify(client).removeObject(captor.capture());
        assertThat(captor.getValue().versionId()).isEqualTo("old-version");
        assertThat(captor.getValue().object()).isEqualTo("目录/中文.txt");
        assertThatThrownBy(() -> adapter.deleteExact(target, permit)).hasFieldOrPropertyWithValue("code", "NAS_COPY_DELETE_PERMIT_USED");
        verify(client, times(1)).removeObject(any());
        verify(client, never()).listBuckets();
        verify(client, never()).listObjects(any());
    }

    @Test void zeroBytesStillGetsFullExactRead() throws Exception {
        var t = target(new byte[0]); present(t, new byte[0]);
        assertThat(adapter.inspect(t).state()).isEqualTo(NasCopyCleanupObjectPort.State.PRESENT_EXACT);
        var cap = ArgumentCaptor.forClass(GetObjectArgs.class);
        verify(client).getObject(cap.capture());
        assertThat(cap.getValue().versionId()).isEqualTo("old-version");
        assertThat(cap.getValue().length()).isNull();
    }

    @Test void absenceNeedsIndependentExactHeadAndOneByteGet() throws Exception {
        doThrow(error("NoSuchVersion")).when(client).statObject(any());
        when(client.getObject(any())).thenThrow(error("NoSuchKey"));
        assertThat(adapter.inspect(target(bytes)).state()).isEqualTo(NasCopyCleanupObjectPort.State.ABSENT_EXACT);
        var cap=ArgumentCaptor.forClass(GetObjectArgs.class);
        verify(client).getObject(cap.capture());
        assertThat(cap.getValue().versionId()).isEqualTo("old-version");
        assertThat(cap.getValue().length()).isEqualTo(1L);
    }

    @Test void forbiddenTimeoutNoBucketAndRangeErrorsNeverProveAbsence() throws Exception {
        for (String code : List.of("AccessDenied", "NoSuchBucket", "InvalidRange")) {
            doThrow(error("NoSuchVersion")).when(client).statObject(any());
            doThrow(error(code)).when(client).getObject(any());
            assertThatThrownBy(() -> adapter.inspect(target(bytes))).hasFieldOrPropertyWithValue("code", "NAS_COPY_OBJECT_INSPECTION_FAILED");
        }
        doThrow(new java.net.SocketTimeoutException("private locator")).when(client).statObject(any());
        assertThatThrownBy(() -> adapter.inspect(target(bytes))).hasMessageNotContaining("private locator").hasCause(null);
        verify(client, never()).removeObject(any());
    }

    @Test void mismatchedVersionEtagShaAndOversizeFailClosed() throws Exception {
        var t=target(bytes); present(t, "othertext".getBytes());
        assertThatThrownBy(() -> adapter.inspect(t)).hasFieldOrPropertyWithValue("code","NAS_COPY_OBJECT_IDENTITY_CHANGED");
        present(t, bytes);
        when(client.statObject(any())).thenReturn(stat(t, "new-version", "other-etag"));
        assertThatThrownBy(() -> adapter.inspect(t)).hasFieldOrPropertyWithValue("code","NAS_COPY_OBJECT_IDENTITY_CHANGED");
        props.setMaxObjectBytes(1);
        assertThatThrownBy(() -> adapter.inspect(t)).hasFieldOrPropertyWithValue("code","NAS_COPY_OBJECT_TOO_LARGE");
    }

    @Test void wrongAndExpiredPermitsCannotTouchSdk() throws Exception {
        var t=target(bytes);
        var other=new NasCopyCleanupObjectPort.Target(2,"MINIO",t.bucket(),t.objectKey(),"new-version",t.etag(),t.checksum(),t.sizeBytes());
        assertThatThrownBy(() -> adapter.deleteExact(t,permit(other,()->{}))).hasFieldOrPropertyWithValue("code","NAS_COPY_DELETE_PERMIT_INVALID");
        var expired=new NasCopyCleanupObjectPort.DeletePermit(t,Instant.EPOCH,Clock.systemUTC(),()->{});
        assertThatThrownBy(() -> adapter.deleteExact(t,expired)).hasFieldOrPropertyWithValue("code","NAS_COPY_DELETE_PERMIT_INVALID");
        verifyNoInteractions(client);
    }

    @Test void configDriftDuringFinalAdmissionPreventsDelete() throws Exception {
        var t=target(bytes); present(t,bytes);
        String digest=adapter.configurationDigest();
        var count=new java.util.concurrent.atomic.AtomicInteger();
        var permit=permit(t,()-> {if(count.incrementAndGet()==2) storage.getMinio().setSecretKey("changed");});
        assertThatThrownBy(()->adapter.deleteExact(t,permit)).hasFieldOrPropertyWithValue("code","NAS_COPY_PROVIDER_CHANGED");
        assertThat(adapter.configurationDigest()).isNotEqualTo(digest).matches("[0-9a-f]{64}");
        verify(client,never()).removeObject(any());
    }

    @Test void ownerLossDuringFinalDeleteAdmissionPreventsTheSynchronousSdkCall() throws Exception {
        var owned = new java.util.concurrent.atomic.AtomicBoolean(true);
        gate = new FileWorkGate(FileWorkGate.Mode.OPEN, 1, state -> { }, () -> {
            if (!owned.get()) throw new IllegalStateException("isolated owner loss");
        });
        adapter = new NasCopyCleanupMinioAdapter(storage, props, new CleanupTestStorageService(storage, client), gate);
        var t = target(bytes); present(t, bytes);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var permit = permit(t, () -> { if (calls.incrementAndGet() == 2) owned.set(false); });
        assertThatThrownBy(() -> adapter.deleteExact(t, permit))
            .hasFieldOrPropertyWithValue("code", "PLATFORM_FILE_MAINTENANCE");
        verify(client, never()).removeObject(any());
        assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.RECOVERY_REQUIRED);
        assertThat(gate.snapshot().activeWork()).isZero();
    }

    @Test void lostDeleteReplyIsUnknownAndCannotRetryPermit() throws Exception {
        var t=target(bytes); present(t,bytes);
        doThrow(new java.net.SocketTimeoutException("locator secret")).when(client).removeObject(any());
        var permit=permit(t,()->{});
        assertThatThrownBy(()->adapter.deleteExact(t,permit)).hasFieldOrPropertyWithValue("code","NAS_COPY_DELETE_OUTCOME_UNKNOWN").hasCause(null);
        assertThatThrownBy(()->adapter.deleteExact(t,permit)).hasFieldOrPropertyWithValue("code","NAS_COPY_DELETE_PERMIT_USED");
        verify(client,times(1)).removeObject(any());
    }

    @Test void unsafeBucketConfigurationIsRejected() throws Exception {
        var t=target(bytes);
        when(client.getBucketPolicy(any())).thenReturn("{\"Statement\":[{\"Effect\":\"Allow\",\"Principal\":\"*\"}]}");
        assertThatThrownBy(()->adapter.inspect(t)).hasFieldOrPropertyWithValue("code","NAS_COPY_BUCKET_NOT_PRIVATE");
        when(client.getBucketPolicy(any())).thenReturn("");
        when(client.getBucketVersioning(any())).thenReturn(new VersioningConfiguration(VersioningConfiguration.Status.SUSPENDED,null));
        assertThatThrownBy(()->adapter.inspect(t)).hasFieldOrPropertyWithValue("code","NAS_COPY_BUCKET_VERSIONING_REQUIRED");
        verify(client,never()).statObject(any());
    }

    @Test void activeSqlTransactionRejectsBeforeAnySdkIo() throws Exception {
        var t=target(bytes);
        var dataSource=new org.springframework.jdbc.datasource.DriverManagerDataSource("jdbc:h2:mem:cleanup-sdk-tx","sa","");
        var manager=new org.springframework.jdbc.datasource.DataSourceTransactionManager(dataSource);
        new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(status -> {
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            assertThatThrownBy(()->adapter.inspect(t)).hasFieldOrPropertyWithValue("code","NAS_COPY_IO_TRANSACTION_FORBIDDEN");
            verifyNoInteractions(client);
        });
    }

    @Test void finalAdmissionCannotLeaveSqlTransactionOpenAcrossDelete() throws Exception {
        var t=target(bytes);present(t,bytes);
        var dataSource=new org.springframework.jdbc.datasource.DriverManagerDataSource("jdbc:h2:mem:cleanup-sdk-final-tx","sa","");
        var manager=new org.springframework.jdbc.datasource.DataSourceTransactionManager(dataSource);
        var transaction=new java.util.concurrent.atomic.AtomicReference<org.springframework.transaction.TransactionStatus>();
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        var permit=permit(t,()-> {
            if(calls.incrementAndGet()==2)
                transaction.set(manager.getTransaction(new org.springframework.transaction.support.DefaultTransactionDefinition()));
        });
        try {
            assertThatThrownBy(()->adapter.deleteExact(t,permit))
                .hasFieldOrPropertyWithValue("code","NAS_COPY_IO_TRANSACTION_FORBIDDEN")
                .hasCause(null).hasMessageNotContaining(t.objectKey()).hasMessageNotContaining(t.versionId());
            assertThat(calls.get()).isEqualTo(2);
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            assertThatThrownBy(()->adapter.deleteExact(t,permit)).hasFieldOrPropertyWithValue("code","NAS_COPY_DELETE_PERMIT_USED");
            verify(client,never()).removeObject(any());
        } finally {
            if(transaction.get()!=null) manager.rollback(transaction.get());
        }
        assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
    }

    @Test void knownAdmissionRejectionCodeIsPreservedButMessageAndCauseAreRedacted() throws Exception {
        var t=target(bytes);present(t,bytes);
        for(int stage:List.of(1,2)) {
            var calls=new java.util.concurrent.atomic.AtomicInteger();
            var permit=permit(t,()-> {
                if(calls.incrementAndGet()==stage) {
                    var failure=new com.zhuoyu.delivery.shared.exception.BusinessException(
                        "NAS_COPY_DELETE_ADMISSION_REJECTED","private/key version-one",org.springframework.http.HttpStatus.CONFLICT);
                    failure.initCause(new IllegalStateException("private-cause"));
                    throw failure;
                }
            });
            assertThatThrownBy(()->adapter.deleteExact(t,permit))
                .hasFieldOrPropertyWithValue("code","NAS_COPY_DELETE_ADMISSION_REJECTED")
                .hasMessageNotContaining("private/key").hasCause(null);
        }
        verify(client,never()).removeObject(any());
    }

    @Test void slowContinuousBodyHasAbsoluteShaDeadlineAndClosesStream() throws Exception {
        var t=target(bytes); present(t,bytes);
        props.setIoTimeoutMs(80);
        var closed=new java.util.concurrent.atomic.AtomicBoolean();
        var slow=new InputStream() {
            @Override public int read() throws IOException {
                try { Thread.sleep(30); } catch(InterruptedException e) { throw new IOException(); }
                if(closed.get()) throw new IOException("closed");
                return 1;
            }
            @Override public void close() { closed.set(true); }
        };
        when(client.getObject(any())).thenReturn(new GetObjectResponse(headers(t,t.versionId(),t.etag()),t.bucket(),null,t.objectKey(),slow));
        long start=System.nanoTime();
        assertThatThrownBy(()->adapter.inspect(t)).hasFieldOrPropertyWithValue("code","NAS_COPY_OBJECT_IO_TIMEOUT");
        assertThat(Duration.ofNanos(System.nanoTime()-start)).isLessThan(Duration.ofSeconds(1));
        assertThat(closed).isTrue();
    }

    @Test void deadlineCloseIgnoringInterruptKeepsMaintenanceDrainingUntilItActuallyExits() throws Exception {
        var t = target(bytes); present(t, bytes);
        props.setIoTimeoutMs(100);
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var exited = new java.util.concurrent.CountDownLatch(1);
        var closes = new java.util.concurrent.atomic.AtomicInteger();
        var response = mock(GetObjectResponse.class);
        when(response.headers()).thenReturn(headers(t, t.versionId(), t.etag()));
        when(response.read(any(byte[].class), anyInt(), anyInt())).thenAnswer(call -> {
            assertThat(entered.await(3, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            throw new IOException("deadline closed");
        });
        doAnswer(call -> {
            if (closes.incrementAndGet() == 1) {
                entered.countDown();
                try {
                    while (release.getCount() != 0) {
                        try { release.await(); } catch (InterruptedException ignored) { }
                    }
                } finally { exited.countDown(); }
            }
            return null;
        }).when(response).close();
        when(client.getObject(any())).thenReturn(response);
        var workers = java.util.concurrent.Executors.newSingleThreadExecutor();
        java.util.concurrent.Future<?> caller = null;
        try {
            caller = workers.submit(() -> {
                try (var parent = gate.open(FileWorkGate.Kind.CLEANUP)) {
                    assertThatThrownBy(() -> adapter.inspect(t))
                        .hasFieldOrPropertyWithValue("code", "NAS_COPY_OBJECT_IO_TIMEOUT");
                }
            });
            assertThat(entered.await(3, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            gate.drain();
            var running = caller;
            assertThatThrownBy(() -> running.get(150, java.util.concurrent.TimeUnit.MILLISECONDS))
                .isInstanceOf(java.util.concurrent.TimeoutException.class);
            assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.DRAINING);
            assertThat(gate.snapshot().activeWork()).isPositive();
        } finally {
            release.countDown();
            assertThat(exited.await(3, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            if (caller != null) caller.get(3, java.util.concurrent.TimeUnit.SECONDS);
            workers.shutdownNow();
            assertThat(workers.awaitTermination(3, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        }
        assertThat(gate.snapshot().activeWork()).isZero();
        assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
    }

    @Test void expirationPolicyAndUnallowedBucketFailClosed() throws Exception {
        var t=target(bytes);
        var rule=mock(LifecycleRule.class);
        when(rule.noncurrentVersionExpiration()).thenReturn(mock(NoncurrentVersionExpiration.class));
        when(client.getBucketLifecycle(any())).thenReturn(new LifecycleConfiguration(List.of(rule)));
        assertThatThrownBy(()->adapter.inspect(t)).hasFieldOrPropertyWithValue("code","NAS_COPY_BUCKET_EXPIRATION_FORBIDDEN");
        props.setAllowedBuckets(Set.of());
        assertThatThrownBy(()->adapter.inspect(t)).hasFieldOrPropertyWithValue("code","NAS_COPY_BUCKET_NOT_ALLOWED");
        verify(client,never()).statObject(any());
    }

    @Test void callbackFailuresAtCheckAndBeginAreRedactedWithoutDelete() throws Exception {
        var t=target(bytes);present(t,bytes);
        for(int stage:List.of(1,2)) {
            var calls=new java.util.concurrent.atomic.AtomicInteger();
            var permit=permit(t,()-> { if(calls.incrementAndGet()==stage) throw new IllegalStateException("private/key version-one"); });
            assertThatThrownBy(()->adapter.deleteExact(t,permit)).hasFieldOrPropertyWithValue("code","NAS_COPY_DELETE_ADMISSION_REJECTED")
                .hasMessageNotContaining("private/key").hasCause(null);
        }
        var unsafe=permit(t,()-> { throw new com.zhuoyu.delivery.shared.exception.BusinessException("private/key", "locator", org.springframework.http.HttpStatus.CONFLICT); });
        assertThatThrownBy(()->adapter.deleteExact(t,unsafe)).hasFieldOrPropertyWithValue("code","NAS_COPY_DELETE_ADMISSION_REJECTED").hasCause(null);
        verify(client,never()).removeObject(any());
    }

    @Test void forgedMissingCodeWithoutHttp404IsNeverAbsence() throws Exception {
        var t=target(bytes);
        for (okhttp3.Response response : java.util.Arrays.asList(
            new okhttp3.Response.Builder().request(new okhttp3.Request.Builder().url("http://127.0.0.1:1").build())
                .protocol(okhttp3.Protocol.HTTP_1_1).code(403).message("forbidden").build(), null)) {
            var forged=new ErrorResponseException(new ErrorResponse("NoSuchKey","private",null,null,null,null,null),response,null);
            doThrow(forged).when(client).statObject(any());
            assertThatThrownBy(()->adapter.inspect(t)).hasFieldOrPropertyWithValue("code","NAS_COPY_OBJECT_INSPECTION_FAILED").hasCause(null);
        }
        verify(client,never()).getObject(any());
    }

    @Test void fullShaReadIsBoundedToExpectedSizePlusOneByte() throws Exception {
        var t=target(bytes);present(t,bytes);
        var reads=new java.util.concurrent.atomic.AtomicInteger();
        var endless=new InputStream(){ @Override public int read(){reads.incrementAndGet();return 1;} };
        when(client.getObject(any())).thenReturn(new GetObjectResponse(headers(t,t.versionId(),t.etag()),t.bucket(),null,t.objectKey(),endless));
        assertThatThrownBy(()->adapter.inspect(t)).hasFieldOrPropertyWithValue("code","NAS_COPY_OBJECT_IDENTITY_CHANGED");
        assertThat(reads.get()).isEqualTo(bytes.length+1);
    }

    static NasCopyCleanupObjectPort.DeletePermit permit(NasCopyCleanupObjectPort.Target target,Runnable live) {
        return new NasCopyCleanupObjectPort.DeletePermit(target,Instant.now().plusSeconds(60),Clock.systemUTC(),live);
    }
    NasCopyCleanupObjectPort.Target target(byte[] content) throws Exception {
        return new NasCopyCleanupObjectPort.Target(1,"MINIO","sdk-cleanup-fixture","目录/中文.txt","old-version","fixture-etag",HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content)),content.length);
    }
    void present(NasCopyCleanupObjectPort.Target t,byte[] content) throws Exception {
        when(client.statObject(any())).thenReturn(stat(t,t.versionId(),t.etag()));
        when(client.getObject(any())).thenAnswer(inv->new GetObjectResponse(headers(t,t.versionId(),t.etag()),t.bucket(),null,t.objectKey(),new ByteArrayInputStream(content)));
    }
    StatObjectResponse stat(NasCopyCleanupObjectPort.Target t,String version,String etag) {
        return new StatObjectResponse(headers(t,version,etag),t.bucket(),null,t.objectKey());
    }
    Headers headers(NasCopyCleanupObjectPort.Target t,String version,String etag) {
        return new Headers.Builder().add("Content-Length",Long.toString(t.sizeBytes())).add("ETag",etag).add("x-amz-version-id",version).add("Last-Modified","Sat, 25 Jul 2026 03:00:00 GMT").build();
    }
    static ErrorResponseException error(String code) {
        var response = new okhttp3.Response.Builder().request(new okhttp3.Request.Builder().url("http://127.0.0.1:1/redacted").build())
            .protocol(okhttp3.Protocol.HTTP_1_1).code(404).message("fixture").build();
        return new ErrorResponseException(new ErrorResponse(code,"private","private","private","private","private","private"),response,null);
    }
}
