package com.zhuoyu.delivery.datasteward.storage.port;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.ResultSet;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

class CanonicalExactSourceGrantServiceTest {

    private static final String FENCE = "f".repeat(64);
    private NamedParameterJdbcTemplate jdbc;
    private CanonicalExactSourceGrantService service;

    @BeforeEach
    void setUp() {
        jdbc = mock(NamedParameterJdbcTemplate.class);
        PlatformTransactionManager transactions = mock(
            PlatformTransactionManager.class
        );
        when(transactions.getTransaction(any(TransactionDefinition.class)))
            .thenReturn(new SimpleTransactionStatus());
        service = new CanonicalExactSourceGrantService(
            jdbc,
            transactions,
            Duration.ofMinutes(2)
        );
    }

    @Test
    void resolvesAndSignsOnlyTheCanonicalDatabasePhysicalBinding()
        throws Exception {
        ResultSet row = canonicalRow();
        when(jdbc.query(
            any(String.class),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            RowMapper<?> mapper = invocation.getArgument(2);
            return List.of(mapper.mapRow(row, 0));
        });

        ExactSourceGrant grant = service.issue(new ExactSourceGrantClaim(
            701L,
            501L,
            3L,
            FENCE
        ));

        assertThat(grant.projectId()).isEqualTo(503L);
        assertThat(grant.sourceObjectVersionId()).isEqualTo(3026L);
        assertThat(grant.storageObjectId()).isEqualTo(4026L);
        assertThat(grant.physicalObjectVersionId()).isEqualTo("physical-v1");
        assertThat(grant.audience())
            .isEqualTo("bim-lw-v2-source-materialization");
        assertThat(grant.toString()).doesNotContain(FENCE, "physical-v1");
    }

    @Test
    void refusesToMintWhenCanonicalContextDoesNotResolveExactlyOnce() {
        when(jdbc.query(
            any(String.class),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            assertThat(invocation.getArgument(0, String.class))
                .contains("model.status = 'PUBLISHED'");
            return List.of();
        });

        assertThatThrownBy(() -> service.issue(new ExactSourceGrantClaim(
            701L,
            501L,
            3L,
            FENCE
        ))).isInstanceOfSatisfying(
            ExactSourceGrantRejectedException.class,
            error -> assertThat(error.code()).isEqualTo(
                "OBJECTIFIED_SOURCE_GRANT_CANONICAL_CONTEXT_UNAVAILABLE"
            )
        );
    }

    @Test
    void resolvesFileDeliveryFromTheSameCanonicalObjectLedgerWithoutModelFence()
        throws Exception {
        ResultSet row = canonicalRow();
        when(row.getString("original_name")).thenReturn("handover.pdf");
        when(jdbc.query(
            any(String.class),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            assertThat(invocation.getArgument(0, String.class))
                .contains("data_file_delivery_cache_attempts")
                .contains("data_file_delivery_cache_entries")
                .contains("storage_object.checksum = cache.source_checksum")
                .contains("storage_object.size_bytes = cache.source_size_bytes")
                .doesNotContain("data_model_integrations");
            @SuppressWarnings("unchecked")
            RowMapper<ExactSourceGrantRequest> mapper = invocation.getArgument(2);
            return List.of(mapper.mapRow(row, 0));
        });

        ExactSourceGrant grant = service.issue(new ExactSourceGrantClaim(
            701L,
            501L,
            3L,
            FENCE,
            ExactSourceGrantPurpose.FILE_DELIVERY
        ));

        assertThat(grant.audience()).isEqualTo("file-delivery-cache-upload");
        assertThat(grant.sourceFormat()).isEqualTo("PDF");
    }

    @Test
    void resolvesLegacyIfcDiscoveryOnlyFromReceivedPolicyScopedEvent()
        throws Exception {
        ResultSet row = canonicalRow();
        when(row.getString("source_mime_type"))
            .thenReturn("application/octet-stream");
        when(jdbc.query(
            any(String.class),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            assertThat(invocation.getArgument(0, String.class))
                .contains("visualization_bim_lw_auto_discovery_events")
                .contains("event.state = 'RECEIVED'")
                .contains("global_policy.enabled = 1")
                .contains("project_policy.enabled = 1")
                .contains("file.current_revision_id = event.revision_id")
                .contains("storage_object.provider = 'MINIO'")
                .contains("LOWER(REPLACE(file.checksum, 'sha256:', '')) =")
                .contains("file.size_bytes = revision.size_bytes")
                .contains("file.mime_type = 'application/octet-stream'")
                .contains("storage_object.content_type = 'application/octet-stream'");
            @SuppressWarnings("unchecked")
            RowMapper<ExactSourceGrantRequest> mapper = invocation.getArgument(2);
            return List.of(mapper.mapRow(row, 0));
        });

        ExactSourceGrant grant = service.issue(new ExactSourceGrantClaim(
            81L,
            3813L,
            1L,
            FENCE,
            ExactSourceGrantPurpose.BIM_LW_DISCOVERY
        ));

        assertThat(grant.audience()).isEqualTo("bim-lw-v2-auto-discovery");
        assertThat(grant.sourceFormat()).isEqualTo("IFC");
    }

    @Test
    void invalidatesAnIssuedGrantWhenCanonicalAccessIsRevokedBeforeDescribe()
        throws Exception {
        AtomicInteger queries = new AtomicInteger();
        ResultSet canonical = canonicalRow();
        stubRows(invocation -> queries.getAndIncrement() == 0
            ? List.of(canonical)
            : List.of());
        ExactSourceGrant grant = issue();

        assertRejected(() -> service.validateDescribe(grant));

        ResultSet restored = canonicalRow();
        stubRows(invocation -> List.of(restored));
        assertThatThrownBy(() -> service.validateDescribe(grant))
            .isInstanceOfSatisfying(
                ExactSourceGrantRejectedException.class,
                error -> assertThat(error.code()).isEqualTo(
                    "OBJECTIFIED_SOURCE_GRANT_REPLAYED"
                )
            );
    }

    @Test
    void invalidatesAnIssuedGrantWhenThePhysicalObjectVersionDriftsBeforeRange()
        throws Exception {
        AtomicInteger queries = new AtomicInteger();
        ResultSet issued = canonicalRow();
        ResultSet drifted = canonicalRow();
        when(drifted.getString("source_physical_object_version_id"))
            .thenReturn("physical-v2");
        stubRows(invocation -> queries.getAndIncrement() < 2
            ? List.of(issued)
            : List.of(drifted));
        ExactSourceGrant grant = issue();
        service.validateDescribe(grant);

        assertRejected(() -> service.authorizeRange(grant, 0L, 1024L));
    }

    @Test
    void rejectsEveryRangeWhenTheLeaseExpiresAfterGrantIssuance()
        throws Exception {
        AtomicInteger queries = new AtomicInteger();
        ResultSet canonical = canonicalRow();
        stubRows(invocation -> queries.getAndIncrement() < 2
            ? List.of(canonical)
            : List.of());
        ExactSourceGrant grant = issue();
        service.validateDescribe(grant);

        assertRejected(() -> service.authorizeRange(grant, 0L, 512L));
    }

    @Test
    void rechecksPublishedModelStatusAtIssueDescribeAndEveryRange()
        throws Exception {
        AtomicInteger queries = new AtomicInteger();
        ResultSet canonical = canonicalRow();
        when(jdbc.query(
            any(String.class),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            assertThat(invocation.getArgument(0, String.class))
                .contains("model.status = 'PUBLISHED'");
            if (queries.getAndIncrement() < 2) {
                @SuppressWarnings("unchecked")
                RowMapper<ExactSourceGrantRequest> mapper =
                    invocation.getArgument(2);
                return List.of(mapper.mapRow(canonical, 0));
            }
            return List.of();
        });
        ExactSourceGrant grant = issue();
        service.validateDescribe(grant);

        assertRejected(() -> service.authorizeRange(grant, 0L, 512L));
        assertThat(queries).hasValue(3);
    }

    @Test
    void canonicalRevalidationIncludesEveryRevocableLifecycleFence()
        throws Exception {
        String source = Files.readString(Path.of(
            "src/main/java/com/zhuoyu/delivery/datasteward/storage/port/"
                + "CanonicalExactSourceGrantService.java"
        ));

        assertThat(source)
            .contains("project.status = 'ACTIVE'")
            .contains("project.asset_status = 'ACTIVE'")
            .contains("model.status = 'PUBLISHED'")
            .contains("model.published_revision_id = job.revision_id")
            .contains("file.delete_token = 0")
            .contains("file.logical_quarantine_record_id IS NULL")
            .contains("file.source_state = 'SOURCE_ACTIVE'")
            .contains("object_version.delete_token = 0")
            .contains("storage_object.delete_token = 0");
    }

    private ExactSourceGrant issue() {
        return service.issue(new ExactSourceGrantClaim(
            701L,
            501L,
            3L,
            FENCE
        ));
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private void stubRows(
        java.util.function.Function<Object, List<ResultSet>> rows
    ) {
        when(jdbc.query(
            any(String.class),
            any(SqlParameterSource.class),
            any(RowMapper.class)
        )).thenAnswer(invocation -> {
            RowMapper mapper = invocation.getArgument(2);
            List<ResultSet> resultSets = rows.apply(invocation);
            java.util.ArrayList<Object> mapped = new java.util.ArrayList<>();
            for (int index = 0; index < resultSets.size(); index++) {
                mapped.add(mapper.mapRow(resultSets.get(index), index));
            }
            return mapped;
        });
    }

    private static void assertRejected(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(
            ExactSourceGrantRejectedException.class,
            error -> assertThat(error.code()).isEqualTo(
                "OBJECTIFIED_SOURCE_GRANT_CANONICAL_CONTEXT_UNAVAILABLE"
            )
        );
    }

    private ResultSet canonicalRow() throws Exception {
        ResultSet row = mock(ResultSet.class);
        when(row.getLong("project_id")).thenReturn(503L);
        when(row.getLong("file_id")).thenReturn(3813L);
        when(row.getLong("revision_id")).thenReturn(9001L);
        when(row.getLong("source_revision_object_id")).thenReturn(9101L);
        when(row.getLong("source_object_version_id")).thenReturn(3026L);
        when(row.getLong("source_storage_object_id")).thenReturn(4026L);
        when(row.getString("source_physical_object_version_id"))
            .thenReturn("physical-v1");
        when(row.getString("source_checksum")).thenReturn("a".repeat(64));
        when(row.getLong("source_size_bytes")).thenReturn(1024L);
        when(row.getString("source_mime_type"))
            .thenReturn("application/x-step");
        when(row.getString("original_name")).thenReturn("model.ifc");
        when(row.getString("canonical_fencing_token")).thenReturn(FENCE);
        return row;
    }
}
