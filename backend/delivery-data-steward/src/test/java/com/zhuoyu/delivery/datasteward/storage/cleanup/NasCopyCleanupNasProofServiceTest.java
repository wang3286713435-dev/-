package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier.Proof;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier.VerifiedContent;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

class NasCopyCleanupNasProofServiceTest {
    private static final String CHECKSUM = "a".repeat(64);
    private static final String LOCATOR = "/private/nas/project/file.bin";
    private JdbcTemplate jdbc;
    private TransactionTemplate transaction;
    private NasGenerationContentSafetyVerifier verifier;
    private VerifiedContent content;
    private Proof contentProof;
    private NasCopyCleanupNasProofService service;

    @BeforeEach
    void setUp() {
        var dataSource = new DriverManagerDataSource("jdbc:h2:mem:nas-proof-" + UUID.randomUUID()
            + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE TABLE core_projects(id BIGINT PRIMARY KEY,deleted INT,status VARCHAR(24))");
        jdbc.execute("CREATE TABLE data_file_resources(id BIGINT PRIMARY KEY,project_id BIGINT,deleted INT,"
            + "logical_quarantine_record_id BIGINT,checksum VARCHAR(64))");
        jdbc.execute("CREATE TABLE data_asset_project_path_mappings(id BIGINT PRIMARY KEY,project_id BIGINT,"
            + "deleted INT,enabled INT,provider_code VARCHAR(24),nas_path VARCHAR(255))");
        jdbc.execute("CREATE TABLE data_file_source_bindings(id BIGINT PRIMARY KEY,file_id BIGINT,project_id BIGINT,"
            + "mapping_id BIGINT,deleted INT,source_state VARCHAR(40),authority_mode VARCHAR(24),source_provider VARCHAR(24),"
            + "stable_observation_count INT,content_state VARCHAR(40),source_locator VARCHAR(255),row_version BIGINT,"
            + "size_bytes BIGINT,source_mtime_millis BIGINT)");
        jdbc.update("INSERT INTO core_projects VALUES(7,0,'ACTIVE')");
        jdbc.update("INSERT INTO data_file_resources VALUES(9,7,0,NULL,?)", CHECKSUM);
        jdbc.update("INSERT INTO data_asset_project_path_mappings VALUES(11,7,0,1,'NAS','/private/nas/project')");
        jdbc.update("INSERT INTO data_file_source_bindings VALUES(13,9,7,11,0,'SOURCE_ACTIVE','NAS_SOURCE','NAS',"
            + "2,'IN_SYNC',?,5,100,123456)", LOCATOR);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        verifier = mock(NasGenerationContentSafetyVerifier.class);
        content = mock(VerifiedContent.class);
        contentProof = mock(Proof.class);
        when(verifier.prepareForIntake(7,9)).thenReturn(content);
        when(content.proof()).thenReturn(contentProof);
        when(contentProof.sourceBindingId()).thenReturn(13L);
        when(contentProof.sourceRowVersion()).thenReturn(5L);
        when(contentProof.sizeBytes()).thenReturn(100L);
        when(contentProof.sourceMtimeMillis()).thenReturn(123456L);
        when(contentProof.checksum()).thenReturn(CHECKSUM);
        when(contentProof.observedAt()).thenReturn(Instant.parse("2026-11-02T00:00:00Z"));
        service = new NasCopyCleanupNasProofService(new NamedParameterJdbcTemplate(jdbc), verifier);
    }

    @Test
    void proofComesFromVerifiedServerContentAndClosesExactlyOnce() throws Exception {
        try (var proof = service.prove(7,9,13,5,100,123456,CHECKSUM)) {
            assertThat(proof.sourceBindingId()).isEqualTo(13);
            assertThat(proof.sourceRowVersion()).isEqualTo(5);
            assertThat(proof.sizeBytes()).isEqualTo(100);
            assertThat(proof.sourceMtimeMillis()).isEqualTo(123456);
            assertThat(proof.checksum()).isEqualTo(CHECKSUM);
            assertThat(proof.observedAt()).isEqualTo(contentProof.observedAt());
            assertThat(proof.sourceLocatorDigest()).isEqualTo(HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(LOCATOR.getBytes(StandardCharsets.UTF_8))));
            verify(content).requireTarget(7,9,13,5,100,123456);
            proof.close();
        }
        verify(content, times(1)).close();
    }

    @Test
    void unscannedAntivirusStatusDoesNotReplaceOrBlockTheIndependentCompleteNasProof() throws Exception {
        when(content.scanState()).thenReturn("NOT_SCANNED");
        try (var proof = service.prove(7,9,13,5,100,123456,CHECKSUM)) {
            assertThat(proof.checksum()).isEqualTo(CHECKSUM);
            proof.requireCurrentSource();
            verify(content, times(2)).requireTarget(7,9,13,5,100,123456);
            verify(content).requireCurrentSource();
        }
        verify(content).close();
    }

    @Test
    void wrongProjectOrFrozenMetadataNeverStartsANasRead() {
        assertThatThrownBy(() -> service.prove(8,9,13,5,100,123456,CHECKSUM))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_SOURCE_CHANGED");
        assertThatThrownBy(() -> service.prove(7,9,14,5,100,123456,CHECKSUM))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_SOURCE_CHANGED");
        assertThatThrownBy(() -> service.prove(7,9,13,6,100,123456,CHECKSUM))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_SOURCE_CHANGED");
        assertThatThrownBy(() -> service.prove(7,9,13,5,101,123456,CHECKSUM))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_SOURCE_CHANGED");
        assertThatThrownBy(() -> service.prove(7,9,13,5,100,123457,CHECKSUM))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_SOURCE_CHANGED");
        verifyNoInteractions(verifier);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "UPDATE core_projects SET status='ARCHIVED'",
        "UPDATE core_projects SET deleted=1",
        "UPDATE data_file_resources SET deleted=1",
        "UPDATE data_file_resources SET logical_quarantine_record_id=99",
        "UPDATE data_asset_project_path_mappings SET project_id=8",
        "UPDATE data_asset_project_path_mappings SET enabled=0",
        "UPDATE data_asset_project_path_mappings SET deleted=1",
        "UPDATE data_asset_project_path_mappings SET provider_code='COS'",
        "UPDATE data_file_source_bindings SET authority_mode='PLATFORM'",
        "UPDATE data_file_source_bindings SET source_provider='COS'",
        "UPDATE data_file_source_bindings SET source_state='MISSING'",
        "UPDATE data_file_source_bindings SET stable_observation_count=1",
        "UPDATE data_file_source_bindings SET content_state='UNSTABLE'",
        "UPDATE data_file_source_bindings SET deleted=1"
    })
    void inactiveOrNonAuthoritativeSourcesRetainWithoutReading(String mutation) {
        jdbc.update(mutation);
        assertThatThrownBy(() -> service.prove(7,9,13,5,100,123456,CHECKSUM))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_SOURCE_CHANGED").hasNoCause();
        verifyNoInteractions(verifier);
    }

    @Test
    void checksumIsComparedToServerBytesNotAClientVerifiedFlag() throws Exception {
        assertThatThrownBy(() -> service.prove(7,9,13,5,100,123456,"b".repeat(64)))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_SOURCE_CHANGED").hasNoCause();
        verify(content).close();
    }

    @Test
    void aMismatchedVerifierProofIsRejectedEvenWhenTargetGuardReturns() throws Exception {
        when(contentProof.sourceBindingId()).thenReturn(999L);
        assertThatThrownBy(() -> service.prove(7,9,13,5,100,123456,CHECKSUM))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_SOURCE_CHANGED");
        verify(content).close();
    }

    @Test
    void remappingDuringPreparationClosesThePreparedDescriptor() throws Exception {
        when(verifier.prepareForIntake(7,9)).thenAnswer(invocation -> {
            jdbc.update("UPDATE data_asset_project_path_mappings SET nas_path='/private/other'");
            return content;
        });
        assertThatThrownBy(() -> service.prove(7,9,13,5,100,123456,CHECKSUM))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_SOURCE_CHANGED").hasNoCause();
        verify(content).close();
    }

    @Test
    void sourceRecheckRunsOutsideTransactionAndDetectsDatabaseDriftAfterRead() throws Exception {
        try (var proof = service.prove(7,9,13,5,100,123456,CHECKSUM)) {
            doAnswer(invocation -> {
                assertThat(org.springframework.transaction.support.TransactionSynchronizationManager
                    .isActualTransactionActive()).isFalse();
                jdbc.update("UPDATE data_file_source_bindings SET source_locator='/private/replaced'");
                return null;
            }).when(content).requireCurrentSource();
            assertThatThrownBy(proof::requireCurrentSource)
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_SOURCE_CHANGED");
            assertThatThrownBy(proof::requireCurrentSource)
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_SOURCE_CHANGED");
            verify(content, never()).close();
        }
        verify(content, times(1)).requireCurrentSource();
        verify(content, times(1)).close();
    }

    @Test
    void transactionCannotStartOrRecheckNasIo() throws Exception {
        transaction.executeWithoutResult(status -> {
            assertThatThrownBy(() -> service.prove(7,9,13,5,100,123456,CHECKSUM))
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_NAS_IO_IN_TRANSACTION");
        });
        verifyNoInteractions(verifier);
        try (var proof = service.prove(7,9,13,5,100,123456,CHECKSUM)) {
            transaction.executeWithoutResult(status -> assertThatThrownBy(proof::requireCurrentSource)
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_NAS_IO_IN_TRANSACTION"));
        }
        verify(content, never()).requireCurrentSource();
        verify(content, times(1)).close();
    }

    @Test
    void databaseCheckInsideReadCommittedPerformsNoContentOperation() throws Exception {
        try (var proof = service.prove(7,9,13,5,100,123456,CHECKSUM)) {
            clearInvocations(content);
            transaction.executeWithoutResult(status -> proof.requireDatabaseSnapshotCurrent());
            verifyNoInteractions(content);
        }
        verify(content).close();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "UPDATE core_projects SET status='ARCHIVED' WHERE id=7",
        "UPDATE data_file_resources SET checksum='changed' WHERE id=9",
        "UPDATE data_asset_project_path_mappings SET nas_path='/changed' WHERE id=11",
        "UPDATE data_file_source_bindings SET row_version=6 WHERE id=13",
        "UPDATE data_file_source_bindings SET source_state='SOURCE_ACTIVE',deleted=0 WHERE id=14"
    })
    void finalSnapshotLocksAllSourceAndParentRowsUntilIntentCommit(String mutation) throws Exception {
        jdbc.update("INSERT INTO data_file_source_bindings SELECT 14,file_id,project_id,mapping_id,1,"
            + "'RETIRED',authority_mode,source_provider,stable_observation_count,content_state,"
            + "'/retired',row_version,size_bytes,source_mtime_millis FROM data_file_source_bindings WHERE id=13");
        try (var proof = service.prove(7,9,13,5,100,123456,CHECKSUM);
             var otherConnection = jdbc.getDataSource().getConnection();
             var executor = Executors.newSingleThreadExecutor()) {
            try (var statement = otherConnection.createStatement()) {
                statement.execute("SET LOCK_TIMEOUT 150");
            }
            clearInvocations(content);
            transaction.executeWithoutResult(status -> {
                proof.requireDatabaseSnapshotCurrent();
                var competingWrite = executor.submit(() -> {
                    try (var statement = otherConnection.createStatement()) {
                        statement.executeUpdate(mutation);
                        return 0;
                    } catch (SQLException failure) {
                        return failure.getErrorCode();
                    }
                });
                try {
                    assertThat(competingWrite.get(5, TimeUnit.SECONDS))
                        .as("another connection must wait for the deletion-intent transaction").isEqualTo(50200);
                } catch (Exception failure) {
                    throw new AssertionError("competing write did not finish within the bounded lock test", failure);
                }
                verifyNoInteractions(content);
            });
            try (var statement = otherConnection.createStatement()) {
                assertThat(statement.executeUpdate(mutation)).isEqualTo(1);
            }
        }
    }

    @Test
    void databaseCheckRequiresAnActualReadCommittedTransaction() throws Exception {
        try (var proof = service.prove(7,9,13,5,100,123456,CHECKSUM)) {
            assertThatThrownBy(proof::requireDatabaseSnapshotCurrent)
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_SOURCE_PROOF_TRANSACTION_REQUIRED");
        }
        verify(content).close();
    }

    @Test
    void repeatableReadCannotApproveAStaleSnapshot() throws Exception {
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        try (var proof = service.prove(7,9,13,5,100,123456,CHECKSUM)) {
            transaction.executeWithoutResult(status -> assertThatThrownBy(proof::requireDatabaseSnapshotCurrent)
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_SOURCE_PROOF_TRANSACTION_REQUIRED"));
        }
        verify(content).close();
    }

    @Test
    void databaseSnapshotDriftRejectsWithoutRehashingInsideTransaction() throws Exception {
        doAnswer(invocation -> {
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return null;
        }).when(content).close();
        try (var proof = service.prove(7,9,13,5,100,123456,CHECKSUM)) {
            jdbc.update("UPDATE data_file_source_bindings SET row_version=6");
            transaction.executeWithoutResult(status -> {
                assertThatThrownBy(proof::requireDatabaseSnapshotCurrent)
                    .hasFieldOrPropertyWithValue("code", "NAS_COPY_SOURCE_CHANGED");
                org.assertj.core.api.Assertions.assertThatCode(() -> verify(content, never()).close()).doesNotThrowAnyException();
            });
            // No afterCompletion auto-close: the owner still holds an invalid descriptor until explicit close.
            verify(content, never()).close();
            assertThatThrownBy(proof::requireCurrentSource).hasFieldOrPropertyWithValue("code", "NAS_COPY_SOURCE_CHANGED");
            transaction.executeWithoutResult(status -> assertThatThrownBy(proof::requireDatabaseSnapshotCurrent)
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_SOURCE_CHANGED"));
            proof.close();
            proof.close();
        }
        verify(content, never()).requireCurrentSource();
        verify(content, times(1)).close();
    }

    @Test
    void verifierAndCloseFailuresNeverLeakPathsOrCauses() throws Exception {
        doThrow(new IllegalStateException("secret /private/nas", new IOException("transport detail")))
            .when(content).requireTarget(anyLong(), anyLong(), anyLong(), anyLong(), anyLong(), anyLong());
        doThrow(new IOException("secret close path")).when(content).close();
        assertThatThrownBy(() -> service.prove(7,9,13,5,100,123456,CHECKSUM))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_SOURCE_PROOF_UNAVAILABLE").hasNoCause()
            .hasMessageNotContaining("secret").hasMessageNotContaining("/private")
            .hasMessageNotContaining("transport");
        verify(content).close();
    }

    @Test
    void failedCloseIsSanitizedAndDoesNotPretendTheDescriptorWasReleased() throws Exception {
        var proof = service.prove(7,9,13,5,100,123456,CHECKSUM);
        doThrow(new IOException("private descriptor details")).doNothing().when(content).close();
        assertThatThrownBy(proof::close).hasFieldOrPropertyWithValue("code", "NAS_COPY_SOURCE_PROOF_UNAVAILABLE")
            .hasNoCause().hasMessageNotContaining("private").hasMessageNotContaining("descriptor");
        assertThatThrownBy(proof::requireCurrentSource).hasFieldOrPropertyWithValue("code", "NAS_COPY_SOURCE_CHANGED");
        // An explicit second attempt may release a failed close; success is then idempotent.
        proof.close();
        proof.close();
        verify(content, times(2)).close();
        verify(content, never()).requireCurrentSource();
    }

    @Test
    void closeInsideTransactionInvalidatesButCannotReleaseTheDescriptor() throws Exception {
        var proof = service.prove(7,9,13,5,100,123456,CHECKSUM);
        transaction.executeWithoutResult(status -> assertThatThrownBy(proof::close)
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_NAS_IO_IN_TRANSACTION"));
        verify(content, never()).close();
        assertThatThrownBy(proof::requireCurrentSource).hasFieldOrPropertyWithValue("code", "NAS_COPY_SOURCE_CHANGED");
        proof.close();
        proof.close();
        verify(content, times(1)).close();
        verify(content, never()).requireCurrentSource();
    }

    @Test
    void databaseFailureDoesNotExposeSqlAndInvalidInputNeverReads() {
        assertThatThrownBy(() -> service.prove(7,9,13,5,100,123456,"not-a-checksum"))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_SOURCE_SNAPSHOT_INVALID");
        jdbc.execute("DROP TABLE data_file_source_bindings");
        assertThatThrownBy(() -> service.prove(7,9,13,5,100,123456,CHECKSUM))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_SOURCE_PROOF_UNAVAILABLE").hasNoCause()
            .hasMessageNotContaining("SELECT").hasMessageNotContaining("data_file").hasMessageNotContaining("JDBC");
        verifyNoInteractions(verifier);
    }

    @Test
    void zeroBytesAndNewContentWithoutAnOldChecksumStillRequireRealProof() throws Exception {
        String empty = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
        jdbc.update("UPDATE data_file_source_bindings SET size_bytes=0,content_state='NEW_CONTENT_READY'");
        jdbc.update("UPDATE data_file_resources SET checksum=''");
        when(contentProof.sizeBytes()).thenReturn(0L);
        when(contentProof.checksum()).thenReturn(empty);
        try (var proof = service.prove(7,9,13,5,0,123456,empty.toUpperCase())) {
            assertThat(proof.sizeBytes()).isZero();
            assertThat(proof.checksum()).isEqualTo(empty);
            proof.requireCurrentSource();
        }
        verify(content).requireCurrentSource();
        verify(content).close();
    }

    @Test
    void unexpectedAbortBeforeOwnershipTransferStillReleasesContent() throws Exception {
        when(content.proof()).thenThrow(new AssertionError("simulated abort"));
        assertThatThrownBy(() -> service.prove(7,9,13,5,100,123456,CHECKSUM))
            .isInstanceOf(AssertionError.class);
        verify(content).close();
    }
}
