package com.zhuoyu.delivery.visualization.bimlw.transfer.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.shared.contract.bimlw.worker.BimWorkerProtocolV1;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerAttemptAccessPort;
import com.zhuoyu.delivery.visualization.bimlw.transfer.BimWorkerOpaqueTokenDeriver;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

class JdbcBimWorkerAttemptAccessAdapterTest {

    private static final String NODE = "bimnode_" + "a".repeat(64);
    private static final String ATTEMPT = "bimattempt_" + "b".repeat(64);
    private static final String CREDENTIAL = "bimcred_" + "c".repeat(64);
    private static final String FENCE = "d".repeat(64);
    private static final String FENCE_DIGEST = sha256(FENCE);
    private static final byte[] TOKEN_KEY = "k".repeat(32).getBytes(
        java.nio.charset.StandardCharsets.UTF_8
    );

    @Test
    void temporaryLeaseAndSourceAccessRecheckCurrentActorAuthority() throws Exception {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var sourceRow = row(CREDENTIAL);
        when(jdbc.query(anyString(), anyMap(), any(RowMapper.class))).thenAnswer(invocation -> {
            RowMapper<Object> mapper = invocation.getArgument(2);
            return List.of(mapper.mapRow(sourceRow, 0));
        });
        var temporary = mock(com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.class);
        when(temporary.isTemporaryProject(org.mockito.ArgumentMatchers.anyLong())).thenReturn(true);
        when(temporary.assessRemoteJob(31L, NODE)).thenReturn(
            com.zhuoyu.delivery.visualization.bimlw.persistence.BimLwV2TemporaryPreviewPolicy.Decision.FORBIDDEN);
        var adapter = new JdbcBimWorkerAttemptAccessAdapter(jdbc, new BimWorkerOpaqueTokenDeriver(TOKEN_KEY), temporary);

        assertThatThrownBy(() -> adapter.authorize(request(CREDENTIAL)))
            .isInstanceOf(SecurityException.class).hasMessage("attempt ownership is unavailable");
        verify(temporary).assessRemoteJob(31L, NODE);
    }

    @Test
    void revalidatesTheCurrentExactMinioSourceWithoutExposingCoordinates()
        throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(
            NamedParameterJdbcTemplate.class
        );
        ResultSet row = row(CREDENTIAL);
        when(jdbc.query(anyString(), anyMap(), any(RowMapper.class)))
            .thenAnswer(invocation -> {
                @SuppressWarnings("unchecked")
                RowMapper<Object> mapper = invocation.getArgument(2);
                return List.of(mapper.mapRow(row, 0));
            });
        JdbcBimWorkerAttemptAccessAdapter adapter =
            adapter(jdbc);

        var result = adapter.authorize(request(CREDENTIAL));

        assertThat(result.attemptId()).isEqualTo(41L);
        assertThat(result.jobId()).isEqualTo(31L);
        assertThat(result.binding()).isEqualTo(binding());
        assertThat(result.source().format().name()).isEqualTo("IFC");
        assertThat(result.source().sourceHandle()).startsWith("bimsource_");
        assertThat(result.source().projectHandle()).startsWith("bimproject_");
        assertThat(result.source().contentSha256()).isEqualTo("e".repeat(64));
        assertThat(result.toString())
            .doesNotContain(CREDENTIAL)
            .doesNotContain("delivery-bim-artifacts")
            .doesNotContain("object/key/with/model.ifc");

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), anyMap(), any(RowMapper.class));
        assertThat(sql.getValue())
            .contains("node.status IN ('ACTIVE', 'PAUSED')")
            .contains("node.revoked_at IS NULL")
            .contains("binding.state = 'ACTIVE'")
            .contains("attempt.lease_epoch = binding.attempt_lease_epoch")
            .contains("attempt.lease_expires_at > UTC_TIMESTAMP(6)")
            .contains("model.published_revision_id = job.revision_id")
            .contains("file.current_revision_id = job.revision_id")
            .contains("source_object.provider = 'MINIO'")
            .contains("source_object.exact_source_pin =")
            .doesNotContain("source_object.bucket")
            .doesNotContain("source_object.object_key");
    }

    @Test
    void rejectsTheBindingWhenTheOpaqueAttemptCredentialDoesNotMatch()
        throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(
            NamedParameterJdbcTemplate.class
        );
        ResultSet row = row(CREDENTIAL);
        when(jdbc.query(anyString(), anyMap(), any(RowMapper.class)))
            .thenAnswer(invocation -> {
                @SuppressWarnings("unchecked")
                RowMapper<Object> mapper = invocation.getArgument(2);
                return List.of(mapper.mapRow(row, 0));
            });
        JdbcBimWorkerAttemptAccessAdapter adapter =
            adapter(jdbc);

        assertThatThrownBy(() -> adapter.authorize(request(
            "bimcred_" + "f".repeat(64)
        )))
            .isInstanceOf(SecurityException.class)
            .hasMessage("attempt ownership is unavailable");
    }

    @Test
    void rejectsZeroOrMultipleAuthoritativeRows() {
        NamedParameterJdbcTemplate jdbc = mock(
            NamedParameterJdbcTemplate.class
        );
        when(jdbc.query(anyString(), anyMap(), any(RowMapper.class)))
            .thenReturn(List.of());
        JdbcBimWorkerAttemptAccessAdapter adapter =
            adapter(jdbc);

        assertThatThrownBy(() -> adapter.authorize(request(CREDENTIAL)))
            .isInstanceOf(SecurityException.class)
            .hasMessage("attempt ownership is unavailable");
    }

    @Test
    void keepsTheLogicalModelHandleStableAcrossJobsAndRevisions()
        throws Exception {
        JdbcBimWorkerAttemptAccessAdapter first = adapterForRow(
            row(CREDENTIAL, "1".repeat(64), 11L, 12L, 14L)
        );
        JdbcBimWorkerAttemptAccessAdapter laterRevision = adapterForRow(
            row(CREDENTIAL, "2".repeat(64), 11L, 12L, 99L)
        );

        String firstHandle = first.authorize(request(CREDENTIAL))
            .source()
            .modelHandle();
        String laterHandle = laterRevision.authorize(request(CREDENTIAL))
            .source()
            .modelHandle();

        assertThat(laterHandle).isEqualTo(firstHandle);
        assertThat(firstHandle).matches("bimmodel_[0-9a-f]{64}");
    }

    @Test
    void separatesLogicalModelHandlesAcrossProjectsOrModels()
        throws Exception {
        String baseline = adapterForRow(
            row(CREDENTIAL, "1".repeat(64), 11L, 12L, 14L)
        ).authorize(request(CREDENTIAL)).source().modelHandle();
        String otherProject = adapterForRow(
            row(CREDENTIAL, "2".repeat(64), 88L, 12L, 14L)
        ).authorize(request(CREDENTIAL)).source().modelHandle();
        String otherModel = adapterForRow(
            row(CREDENTIAL, "3".repeat(64), 11L, 77L, 14L)
        ).authorize(request(CREDENTIAL)).source().modelHandle();

        assertThat(otherProject).isNotEqualTo(baseline);
        assertThat(otherModel).isNotEqualTo(baseline);
        assertThat(otherProject).isNotEqualTo(otherModel);
    }

    private static JdbcBimWorkerAttemptAccessAdapter adapterForRow(
        ResultSet row
    ) {
        NamedParameterJdbcTemplate jdbc = mock(
            NamedParameterJdbcTemplate.class
        );
        when(jdbc.query(anyString(), anyMap(), any(RowMapper.class)))
            .thenAnswer(invocation -> {
                @SuppressWarnings("unchecked")
                RowMapper<Object> mapper = invocation.getArgument(2);
                return List.of(mapper.mapRow(row, 0));
            });
        return adapter(jdbc);
    }

    private static JdbcBimWorkerAttemptAccessAdapter adapter(
        NamedParameterJdbcTemplate jdbc
    ) {
        return new JdbcBimWorkerAttemptAccessAdapter(
            jdbc,
            new BimWorkerOpaqueTokenDeriver(TOKEN_KEY)
        );
    }

    private static BimWorkerAttemptAccessPort.AuthorizationRequest request(
        String credential
    ) {
        return new BimWorkerAttemptAccessPort.AuthorizationRequest(
            NODE,
            binding(),
            credential
        );
    }

    private static BimWorkerProtocolV1.WorkerBinding binding() {
        return new BimWorkerProtocolV1.WorkerBinding(
            NODE,
            ATTEMPT,
            7L,
            FENCE_DIGEST
        );
    }

    private static ResultSet row(String credential) throws Exception {
        return row(credential, "1".repeat(64), 11L, 12L, 14L);
    }

    private static ResultSet row(
        String credential,
        String jobKey,
        long projectId,
        long modelId,
        long revisionId
    ) throws Exception {
        ResultSet row = mock(ResultSet.class);
        when(row.getLong("attempt_id")).thenReturn(41L);
        when(row.getLong("job_id")).thenReturn(31L);
        when(row.getLong("project_id")).thenReturn(projectId);
        when(row.getLong("model_id")).thenReturn(modelId);
        when(row.getLong("file_id")).thenReturn(13L);
        when(row.getLong("revision_id")).thenReturn(revisionId);
        when(row.getLong("source_revision_object_id")).thenReturn(15L);
        when(row.getLong("source_object_version_id")).thenReturn(16L);
        when(row.getLong("source_storage_object_id")).thenReturn(17L);
        when(row.getString("source_physical_object_version_id"))
            .thenReturn("opaque-minio-version");
        when(row.getString("job_key")).thenReturn(jobKey);
        when(row.getString("node_handle")).thenReturn(NODE);
        when(row.getString("attempt_handle")).thenReturn(ATTEMPT);
        when(row.getString("credential_hash")).thenReturn(sha256(credential));
        when(row.getLong("attempt_lease_epoch")).thenReturn(7L);
        when(row.getString("fencing_token")).thenReturn(FENCE);
        when(row.getString("fencing_token_digest")).thenReturn(FENCE_DIGEST);
        when(row.getString("lease_owner")).thenReturn("remote-node-lease");
        when(row.getTimestamp("lease_expires_at")).thenReturn(
            Timestamp.from(Instant.parse("2026-08-08T12:00:00Z"))
        );
        when(row.getLong("source_size_bytes")).thenReturn(34_639_036L);
        when(row.getString("source_checksum")).thenReturn("e".repeat(64));
        when(row.getString("source_mime_type")).thenReturn("application/ifc");
        return row;
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(
                    value.getBytes(java.nio.charset.StandardCharsets.UTF_8)
                )
            );
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
