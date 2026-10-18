package com.zhuoyu.delivery.visualization.bimlw.persistence.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.shared.contract.bimlw.BimArtifactManifestV2;
import java.sql.ResultSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

class BimLwV2AttemptContextRepositoryTest {

    private static final String CHECKSUM = "a".repeat(64);
    private static final String FENCING_TOKEN = "b".repeat(64);
    private static final String ASSET_UUID = "75fc1d47-da52-4737-9491-b8a825a4e2d0";
    private static final String IFC_PROVIDER_VERSION =
        "sha256:" + "d".repeat(64);

    @Test
    void locksAndReturnsTheOpaqueCanonicalExecutionContext() throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any(TransactionDefinition.class)))
            .thenReturn(new SimpleTransactionStatus());
        when(jdbc.query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            RowMapper<?> mapper = invocation.getArgument(2);
            return List.of(mapper.mapRow(validRow(), 0));
        });
        BimLwV2AttemptContextRepository repository =
            new BimLwV2AttemptContextRepository(jdbc, transactions);

        BimLwV2AttemptContext context = repository.loadForExecution(
            new BimLwV2AttemptClaim(701L, 501L, 3L, FENCING_TOKEN)
        );

        assertThat(context.canonicalAssetUuid()).isEqualTo(ASSET_UUID);
        assertThat(context).isEqualTo(new BimLwV2AttemptContext(
            701L,
            501L,
            2,
            3L,
            FENCING_TOKEN,
            503L,
            601L,
            3813L,
            ASSET_UUID,
            9001L,
            9101L,
            3026L,
            4026L,
            "physical-v1",
            CHECKSUM,
            1024L,
            "application/x-step",
            "BIM_VIEW",
            BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION,
            "IFC_OPEN_SOURCE",
            new BimLwV2DesiredTarget(
                "ifc-worker@sha256:worker",
                "web-ifc-0.0.75",
                "c".repeat(64),
                IFC_PROVIDER_VERSION
            )
        ));
        assertThat(context.toString())
            .doesNotContain(
                "bucket", "objectKey", "storageUri", "NAS", FENCING_TOKEN
            );

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(jdbc).query(
            sql.capture(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        );
        assertThat(sql.getValue())
            .contains("FOR UPDATE")
            .contains("file.asset_uuid AS canonical_asset_uuid")
            .doesNotContain("bucket", "object_key", "storage_uri", "storage_key");
    }

    @Test
    void reloadsTheSameOwnedContextWhileARecoverablePublicationIsValidating()
        throws Exception {
        ResultSet row = validRow();
        when(row.getString("attempt_status")).thenReturn("VALIDATING");

        BimLwV2AttemptContext context = repositoryReturning(row)
            .loadForPublication(
                new BimLwV2AttemptClaim(701L, 501L, 3L, FENCING_TOKEN)
            );

        assertThat(context.attemptId()).isEqualTo(701L);
        assertThat(context.sourceObjectVersionId()).isEqualTo(3026L);
    }

    @Test
    void rejectsAnExpiredLease() throws Exception {
        ResultSet row = validRow();
        when(row.getInt("lease_valid")).thenReturn(0);
        BimLwV2AttemptContextRepository repository = repositoryReturning(row);

        assertThatThrownBy(() -> repository.loadForExecution(
            new BimLwV2AttemptClaim(701L, 501L, 3L, FENCING_TOKEN)
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("lease expired");
    }

    @Test
    void rejectsAStaleFenceWithoutEchoingEitherToken() throws Exception {
        BimLwV2AttemptContextRepository repository = repositoryReturning(validRow());
        String staleToken = "d".repeat(64);

        assertThatThrownBy(() -> repository.loadForExecution(
            new BimLwV2AttemptClaim(701L, 501L, 3L, staleToken)
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("BIM-LW attempt fence does not match")
            .hasMessageNotContaining(staleToken)
            .hasMessageNotContaining(FENCING_TOKEN);
    }

    @Test
    void rejectsANonExecutableJobOrAttemptState() throws Exception {
        ResultSet row = validRow();
        when(row.getString("attempt_status")).thenReturn("SUPERSEDED");
        BimLwV2AttemptContextRepository repository = repositoryReturning(row);

        assertThatThrownBy(() -> repository.loadForExecution(
            new BimLwV2AttemptClaim(701L, 501L, 3L, FENCING_TOKEN)
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("BIM-LW attempt is not executable");
    }

    @Test
    void rejectsASupersededModelOrFileRevision() throws Exception {
        ResultSet row = validRow();
        when(row.getLong("file_current_revision_id")).thenReturn(9002L);
        BimLwV2AttemptContextRepository repository = repositoryReturning(row);

        assertThatThrownBy(() -> repository.loadForExecution(
            new BimLwV2AttemptClaim(701L, 501L, 3L, FENCING_TOKEN)
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("BIM-LW canonical source was superseded");
    }

    @Test
    void rejectsABlankCanonicalAssetUuid() throws Exception {
        ResultSet row = validRow();
        when(row.getString("canonical_asset_uuid")).thenReturn("   ");

        assertThatThrownBy(() -> repositoryReturning(row).loadForExecution(
            new BimLwV2AttemptClaim(701L, 501L, 3L, FENCING_TOKEN)
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("BIM-LW canonical asset UUID is invalid");
    }

    @Test
    void rejectsAMalformedCanonicalAssetUuid() throws Exception {
        ResultSet row = validRow();
        when(row.getString("canonical_asset_uuid")).thenReturn("not-a-uuid");

        assertThatThrownBy(() -> repositoryReturning(row).loadForExecution(
            new BimLwV2AttemptClaim(701L, 501L, 3L, FENCING_TOKEN)
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("BIM-LW canonical asset UUID is invalid");
    }

    @Test
    void rejectsANonMinioOrNonObjectStoredSource() throws Exception {
        ResultSet row = validRow();
        when(row.getString("source_object_provider")).thenReturn("NAS");
        BimLwV2AttemptContextRepository repository = repositoryReturning(row);

        assertThatThrownBy(() -> repository.loadForExecution(
            new BimLwV2AttemptClaim(701L, 501L, 3L, FENCING_TOKEN)
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("BIM-LW canonical source is not object-stored");
    }

    @Test
    void rejectsChecksumOrSizeDriftAcrossTheCanonicalLedger() throws Exception {
        ResultSet row = validRow();
        when(row.getString("source_object_checksum")).thenReturn("e".repeat(64));
        BimLwV2AttemptContextRepository repository = repositoryReturning(row);

        assertThatThrownBy(() -> repository.loadForExecution(
            new BimLwV2AttemptClaim(701L, 501L, 3L, FENCING_TOKEN)
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("BIM-LW canonical source checksum or size mismatch");
    }

    @Test
    void rejectsConflictingSourceMimeMetadata() throws Exception {
        ResultSet row = validRow();
        when(row.getString("source_version_mime_type"))
            .thenReturn("application/octet-stream");
        BimLwV2AttemptContextRepository repository = repositoryReturning(row);

        assertThatThrownBy(() -> repository.loadForExecution(
            new BimLwV2AttemptClaim(701L, 501L, 3L, FENCING_TOKEN)
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("BIM-LW canonical source MIME mismatch");
    }

    @Test
    void rejectsMissingOrDuplicateContextRows() throws Exception {
        ResultSet first = validRow();
        ResultSet second = validRow();

        assertThatThrownBy(() -> repositoryReturningRows(List.of(first, second))
            .loadForExecution(new BimLwV2AttemptClaim(
                701L, 501L, 3L, FENCING_TOKEN
            )))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("BIM-LW attempt context does not exist");

        assertThatThrownBy(() -> repositoryReturningRows(List.of())
            .loadForExecution(new BimLwV2AttemptClaim(
                701L, 501L, 3L, FENCING_TOKEN
            )))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("BIM-LW attempt context does not exist");
    }

    @Test
    void rejectsMalformedClaimsBeforeReadingTheLedger() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        BimLwV2AttemptContextRepository repository =
            new BimLwV2AttemptContextRepository(jdbc, transactions);

        assertThatThrownBy(() -> repository.loadForExecution(null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("BIM-LW attempt claim is invalid");
        assertThatThrownBy(() -> repository.loadForExecution(
            new BimLwV2AttemptClaim(0L, 501L, 3L, FENCING_TOKEN)
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> repository.loadForExecution(
            new BimLwV2AttemptClaim(701L, 501L, 3L, "not-a-fence")
        )).isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(jdbc, transactions);
    }

    @Test
    void rejectsDeletedOrArchivedProjectModelFileBindings() throws Exception {
        ResultSet row = validRow();
        when(row.getString("project_asset_status")).thenReturn("ARCHIVED");
        BimLwV2AttemptContextRepository repository = repositoryReturning(row);

        assertThatThrownBy(() -> repository.loadForExecution(
            new BimLwV2AttemptClaim(701L, 501L, 3L, FENCING_TOKEN)
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("BIM-LW canonical binding is inactive");
    }

    @Test
    void rejectsAFileWhoseBusinessLifecycleIsArchived() throws Exception {
        ResultSet row = validRow();
        when(row.getString("file_process_status")).thenReturn("ARCHIVED");
        BimLwV2AttemptContextRepository repository = repositoryReturning(row);

        assertThatThrownBy(() -> repository.loadForExecution(
            new BimLwV2AttemptClaim(701L, 501L, 3L, FENCING_TOKEN)
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("BIM-LW canonical binding is inactive");
    }

    @Test
    void rejectsAnInactiveProjectEvenWhenItsAssetStatusLooksActive() throws Exception {
        ResultSet row = validRow();
        when(row.getString("project_status")).thenReturn("DISABLED");

        assertThatThrownBy(() -> repositoryReturning(row).loadForExecution(
            new BimLwV2AttemptClaim(701L, 501L, 3L, FENCING_TOKEN)
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("BIM-LW canonical binding is inactive");
    }

    @Test
    void rejectsAQuarantinedOrSoftDeletedCanonicalBinding() throws Exception {
        ResultSet quarantined = validRow();
        when(quarantined.getObject("file_logical_quarantine_record_id"))
            .thenReturn(991L);
        assertThatThrownBy(() -> repositoryReturning(quarantined).loadForExecution(
            new BimLwV2AttemptClaim(701L, 501L, 3L, FENCING_TOKEN)
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("BIM-LW canonical binding is inactive");

        ResultSet softDeletedObject = validRow();
        when(softDeletedObject.getLong("source_object_delete_token"))
            .thenReturn(44L);
        assertThatThrownBy(() -> repositoryReturning(softDeletedObject).loadForExecution(
            new BimLwV2AttemptClaim(701L, 501L, 3L, FENCING_TOKEN)
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("BIM-LW canonical binding is inactive");
    }

    @Test
    void acceptsTheSameCompletedOrNotRequiredObjectificationReadinessStates()
        throws Exception {
        ResultSet row = validRow();
        when(row.getString("source_version_migration_status"))
            .thenReturn("NOT_REQUIRED");
        when(row.getString("source_object_migration_status"))
            .thenReturn("NOT_REQUIRED");

        BimLwV2AttemptContext context = repositoryReturning(row).loadForExecution(
            new BimLwV2AttemptClaim(701L, 501L, 3L, FENCING_TOKEN)
        );

        assertThat(context.sourceObjectVersionId()).isEqualTo(3026L);
    }

    @Test
    void bindsTheAttemptProviderVersionIntoTheRuntimeTarget() throws Exception {
        BimLwV2AttemptContext context = repositoryReturning(validRow())
            .loadForExecution(
                new BimLwV2AttemptClaim(701L, 501L, 3L, FENCING_TOKEN)
            );

        assertThat(context.desiredTarget().providerVersion())
            .isEqualTo(IFC_PROVIDER_VERSION);
    }

    @Test
    void rejectsAnUnpinnedAttemptProviderVersion() throws Exception {
        ResultSet row = validRow();
        when(row.getString("attempt_provider_version")).thenReturn("latest");

        assertThatThrownBy(() -> repositoryReturning(row).loadForExecution(
            new BimLwV2AttemptClaim(701L, 501L, 3L, FENCING_TOKEN)
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("BIM-LW desired target is incomplete");
    }

    @Test
    void rejectsAMissingDesiredConverterVersion() throws Exception {
        ResultSet row = validRow();
        when(row.getString("desired_converter_version")).thenReturn(null);

        assertThatThrownBy(() -> repositoryReturning(row).loadForExecution(
            new BimLwV2AttemptClaim(701L, 501L, 3L, FENCING_TOKEN)
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("BIM-LW desired target is incomplete");
    }

    @Test
    void rejectsAnAttemptWhoseExecutionTargetDriftsFromTheJobTarget() throws Exception {
        ResultSet row = validRow();
        when(row.getString("attempt_converter_version"))
            .thenReturn("web-ifc-0.0.74");

        assertThatThrownBy(() -> repositoryReturning(row).loadForExecution(
            new BimLwV2AttemptClaim(701L, 501L, 3L, FENCING_TOKEN)
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("BIM-LW attempt execution target differs from desired target");
    }

    @Test
    void checkpointsTheFenceBeforeLaterRangeStageAndPublishSteps() throws Exception {
        ResultSet row = validRow();
        when(row.getString("attempt_status")).thenReturn("PUBLISHING");
        BimLwV2AttemptContextRepository repository = repositoryReturning(row);

        repository.assertStillOwned(
            new BimLwV2AttemptClaim(701L, 501L, 3L, FENCING_TOKEN)
        );

        when(row.getInt("lease_valid")).thenReturn(0);
        assertThatThrownBy(() -> repository.assertStillOwned(
            new BimLwV2AttemptClaim(701L, 501L, 3L, FENCING_TOKEN)
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("BIM-LW attempt lease expired");
    }

    @Test
    void checkpointsTheCanonicalRevisionBeforeEveryLaterExternalBoundary()
        throws Exception {
        ResultSet row = validRow();
        when(row.getString("attempt_status")).thenReturn("PUBLISHING");
        when(row.getLong("file_current_revision_id")).thenReturn(9002L);
        BimLwV2AttemptContextRepository repository = repositoryReturning(row);

        assertThatThrownBy(() -> repository.assertStillOwned(
            new BimLwV2AttemptClaim(701L, 501L, 3L, FENCING_TOKEN)
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("BIM-LW canonical source was superseded");
    }

    private BimLwV2AttemptContextRepository repositoryReturning(ResultSet row) {
        return repositoryReturningRows(List.of(row));
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private BimLwV2AttemptContextRepository repositoryReturningRows(
        List<ResultSet> rows
    ) {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any(TransactionDefinition.class)))
            .thenReturn(new SimpleTransactionStatus());
        when(jdbc.query(
            anyString(),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            RowMapper<?> mapper = invocation.getArgument(2);
            java.util.ArrayList<Object> mapped = new java.util.ArrayList<>();
            for (int index = 0; index < rows.size(); index++) {
                mapped.add(mapper.mapRow(rows.get(index), index));
            }
            return mapped;
        });
        return new BimLwV2AttemptContextRepository(jdbc, transactions);
    }

    private ResultSet validRow() throws Exception {
        ResultSet row = mock(ResultSet.class);
        when(row.getLong("attempt_id")).thenReturn(701L);
        when(row.getLong("job_id")).thenReturn(501L);
        when(row.getInt("attempt_no")).thenReturn(2);
        when(row.getLong("project_id")).thenReturn(503L);
        when(row.getLong("model_id")).thenReturn(601L);
        when(row.getLong("file_id")).thenReturn(3813L);
        when(row.getString("canonical_asset_uuid")).thenReturn(ASSET_UUID);
        when(row.getLong("revision_id")).thenReturn(9001L);
        when(row.getLong("source_revision_object_id")).thenReturn(9101L);
        when(row.getLong("source_object_version_id")).thenReturn(3026L);
        when(row.getLong("source_storage_object_id")).thenReturn(4026L);
        when(row.getString("source_physical_object_version_id"))
            .thenReturn("physical-v1");
        when(row.getString("job_source_checksum")).thenReturn(CHECKSUM);
        when(row.getLong("job_source_size_bytes")).thenReturn(1024L);
        when(row.getString("resolved_source_mime_type"))
            .thenReturn("application/x-step");
        when(row.getString("desired_profile")).thenReturn("BIM_VIEW");
        when(row.getString("package_schema_version"))
            .thenReturn(BimArtifactManifestV2.EXACT_SOURCE_SCHEMA_VERSION);
        when(row.getString("provider_id")).thenReturn("IFC_OPEN_SOURCE");
        when(row.getString("attempt_provider_version"))
            .thenReturn(IFC_PROVIDER_VERSION);
        when(row.getString("desired_worker_build_id"))
            .thenReturn("ifc-worker@sha256:worker");
        when(row.getString("desired_converter_version"))
            .thenReturn("web-ifc-0.0.75");
        when(row.getString("desired_config_digest")).thenReturn("c".repeat(64));
        when(row.getString("attempt_worker_build_id"))
            .thenReturn("ifc-worker@sha256:worker");
        when(row.getString("attempt_converter_version"))
            .thenReturn("web-ifc-0.0.75");
        when(row.getString("attempt_config_digest")).thenReturn("c".repeat(64));
        when(row.getString("job_status")).thenReturn("RUNNING");
        when(row.getString("attempt_status")).thenReturn("RUNNING");
        when(row.getLong("lease_epoch")).thenReturn(3L);
        when(row.getString("fencing_token")).thenReturn(FENCING_TOKEN);
        when(row.getInt("lease_valid")).thenReturn(1);
        when(row.getInt("project_deleted")).thenReturn(0);
        when(row.getString("project_status")).thenReturn("ACTIVE");
        when(row.getString("project_asset_status")).thenReturn("ACTIVE");
        when(row.getInt("model_deleted")).thenReturn(0);
        when(row.getLong("model_delete_token")).thenReturn(0L);
        when(row.getObject("model_archived_at")).thenReturn(null);
        when(row.getLong("model_published_revision_id")).thenReturn(9001L);
        when(row.getInt("file_deleted")).thenReturn(0);
        when(row.getLong("file_delete_token")).thenReturn(0L);
        when(row.getObject("file_logical_quarantine_record_id")).thenReturn(null);
        when(row.getString("file_source_state")).thenReturn("SOURCE_ACTIVE");
        when(row.getString("file_process_status")).thenReturn("READY");
        when(row.getLong("file_current_revision_id")).thenReturn(9001L);
        when(row.getString("revision_status")).thenReturn("READY");
        when(row.getString("revision_checksum")).thenReturn(CHECKSUM);
        when(row.getLong("revision_size_bytes")).thenReturn(1024L);
        when(row.getString("revision_mime_type")).thenReturn("application/x-step");
        when(row.getInt("source_current_read")).thenReturn(1);
        when(row.getObject("source_retired_at")).thenReturn(null);
        when(row.getInt("source_version_active")).thenReturn(1);
        when(row.getInt("source_version_deleted")).thenReturn(0);
        when(row.getLong("source_version_delete_token")).thenReturn(0L);
        when(row.getString("source_version_state")).thenReturn("OBJECT_STORED");
        when(row.getString("source_version_migration_status")).thenReturn("COMPLETED");
        when(row.getString("source_version_checksum")).thenReturn(CHECKSUM);
        when(row.getObject("source_version_size_bytes", Long.class)).thenReturn(1024L);
        when(row.getString("source_version_mime_type")).thenReturn("application/x-step");
        when(row.getLong("source_version_storage_object_id")).thenReturn(4026L);
        when(row.getLong("source_object_id")).thenReturn(4026L);
        when(row.getInt("source_object_deleted")).thenReturn(0);
        when(row.getLong("source_object_delete_token")).thenReturn(0L);
        when(row.getString("source_object_provider")).thenReturn("MINIO");
        when(row.getString("source_object_state")).thenReturn("OBJECT_STORED");
        when(row.getString("source_object_migration_status")).thenReturn("COMPLETED");
        when(row.getString("source_object_checksum")).thenReturn(CHECKSUM);
        when(row.getObject("source_object_size_bytes", Long.class)).thenReturn(1024L);
        when(row.getString("source_object_mime_type")).thenReturn("application/x-step");
        when(row.getString("source_object_physical_version_id"))
            .thenReturn("physical-v1");
        return row;
    }
}
