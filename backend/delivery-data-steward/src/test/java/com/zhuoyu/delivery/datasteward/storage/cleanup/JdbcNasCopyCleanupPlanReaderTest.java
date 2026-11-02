package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

class JdbcNasCopyCleanupPlanReaderTest {
    private static final Instant NOW = Instant.parse("2026-11-03T12:00:00Z");
    private static final String MANIFEST = "a".repeat(64);
    private static final long MAX_SEQUENCE = 4_294_967_295L;

    @Test
    void emptyPlanAndEveryActualItemStateHaveExplicitCounts() {
        var f = fixture();
        var empty = f.reader.summary(1, f.plan);
        assertThat(empty.itemCounts()).containsOnlyKeys("READY", "RETAINED", "DELETE_REQUESTED",
            "OUTCOME_UNKNOWN", "ABSENT_CONFIRMED", "FAILED");
        assertThat(empty.itemCounts().values()).allMatch(value -> value == 0);
        assertThat(f.reader.items(1, f.plan, null, 100)).isEmpty();
        int sequence = 0;
        for (var state : NasCopyCleanupPolicy.ItemState.values()) f.item(++sequence, state.name(), null, 42L);
        var summary = f.reader.summary(1, f.plan);
        assertThat(summary.planHandle()).isEqualTo(f.plan);
        assertThat(summary.status()).isEqualTo("DRAFT");
        assertThat(summary.manifestDigest()).isEqualTo(MANIFEST);
        assertThat(summary.itemCounts().values()).allMatch(value -> value == 1);
        assertThat(summary.rowVersion()).isEqualTo(1);
        assertThat(summary.expired()).isFalse();
        assertThat(summary.maxDeleteBytes()).isEqualTo(10_000);
        assertThatThrownBy(() -> summary.itemCounts().put("READY", 99L)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void keysetPagesAreOrderedBoundedAndDoNotRepeatItems() {
        var f = fixture();
        for (int i = 1; i <= 105; i++) f.item(i, "READY", null, null);
        var first = f.reader.items(1, f.plan, null, 100);
        var second = f.reader.items(1, f.plan, first.getLast().sequence(), 100);
        assertThat(first).hasSize(100);
        assertThat(second).hasSize(5);
        assertThat(first.getFirst().sequence()).isEqualTo(1);
        assertThat(first.getLast().sequence()).isEqualTo(100);
        assertThat(second.getLast().sequence()).isEqualTo(105);
        var handles = new HashSet<String>();
        first.forEach(item -> assertThat(handles.add(item.itemHandle())).isTrue());
        second.forEach(item -> assertThat(handles.add(item.itemHandle())).isTrue());
        assertThat(f.reader.items(1, f.plan, 105L, 1)).isEmpty();
        assertThatThrownBy(() -> first.clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void cursorAndLimitRespectUnsignedSequenceAndOneHundredItemBounds() {
        var f = fixture();
        f.item(MAX_SEQUENCE, "READY", null, 0L);
        assertThat(f.reader.items(1, f.plan, MAX_SEQUENCE - 1, 1)).extracting("sequence").containsExactly(MAX_SEQUENCE);
        assertThat(f.reader.items(1, f.plan, MAX_SEQUENCE, 1)).isEmpty();
        for (long cursor : new long[] {-1, 0, MAX_SEQUENCE + 1, Long.MAX_VALUE}) {
            assertThatThrownBy(() -> f.reader.items(1, f.plan, cursor, 1))
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_PAGE_INVALID").hasNoCause();
        }
        for (int limit : new int[] {-1, 0, 101, Integer.MAX_VALUE}) {
            assertThatThrownBy(() -> f.reader.items(1, f.plan, null, limit))
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_PAGE_INVALID").hasNoCause();
        }
    }

    @Test
    void unknownCrossProjectGuessedAndMaliciousPlanHandlesAreIndistinguishable() {
        var f = fixture();
        f.item(1, "READY", null, 42L);
        for (String handle : new String[] {null, "", "1", "ncp_" + UUID.randomUUID(),
                f.plan.toUpperCase(), f.plan + "' OR 1=1 --", f.plan + "\n", "nci_" + UUID.randomUUID()}) {
            assertNotFound(f, 1, handle);
        }
        assertNotFound(f, 2, f.plan);
        assertNotFound(f, 0, f.plan);
        assertNotFound(f, -1, f.plan);
    }

    @Test
    void returnedJsonContainsOnlySafeProjectionAndNeverTreatsAbsenceAsFreedBytes() throws Exception {
        var f = fixture();
        String item = f.item(1, "ABSENT_CONFIRMED", "NAS_COPY_REFERENCES_CLEAR", 42L);
        var mapper = new ObjectMapper().findAndRegisterModules();
        var summary = mapper.valueToTree(f.reader.summary(1, f.plan));
        var listed = mapper.valueToTree(f.reader.items(1, f.plan, null, 1).getFirst());
        var summaryFields = new ArrayList<String>();
        summary.fieldNames().forEachRemaining(summaryFields::add);
        assertThat(summaryFields).containsExactlyInAnyOrder("planHandle", "status", "manifestDigest", "rowVersion",
            "cutoffAt", "expiresAt", "expired", "maxDeleteBytes", "itemCounts");
        var itemFields = new ArrayList<String>();
        listed.fieldNames().forEachRemaining(itemFields::add);
        assertThat(itemFields).containsExactlyInAnyOrder("itemHandle", "sequence", "status", "reasonCode", "sizeBytes", "rowVersion");
        assertThat(listed.get("itemHandle").asText()).isEqualTo(item);
        String json = mapper.writeValueAsString(List.of(summary, listed));
        assertThat(json).doesNotContain("storageObjectId", "fileId", "sourceBinding", "bucket", "objectKey",
            "physicalVersion", "lease", "token", "allowedActions", "DeletePermit", "freed", "reclaimed",
            "private-locator", "private-key", "private-version", "870001");
    }

    @Test
    void expiredPlansRemainVisibleWithoutActionAuthorityOrWrites() {
        var f = fixture();
        f.item(1, "READY", null, 42L);
        f.jdbc.update("UPDATE data_nas_copy_cleanup_plans SET expires_at=?", Timestamp.from(NOW));
        var before = f.jdbc.queryForList("SELECT status,row_version,expires_at FROM data_nas_copy_cleanup_plans");
        assertThat(f.reader.summary(1, f.plan).expired()).isTrue();
        assertThat(f.reader.items(1, f.plan, null, 1)).extracting("status").containsExactly("READY");
        assertThat(f.jdbc.queryForList("SELECT status,row_version,expires_at FROM data_nas_copy_cleanup_plans")).isEqualTo(before);
    }

    @Test
    void unknownPlanOrOffPageItemStateFailsClosedRatherThanDisappearingFromCounts() {
        var f = fixture();
        f.item(1, "READY", null, 42L);
        f.item(2, "UNKNOWN_PRIVATE_STATE", null, 42L);
        assertThatThrownBy(() -> f.reader.summary(1, f.plan)).hasFieldOrPropertyWithValue("code", "NAS_COPY_ITEM_STATE_INVALID");
        assertThatThrownBy(() -> f.reader.items(1, f.plan, null, 1)).hasFieldOrPropertyWithValue("code", "NAS_COPY_ITEM_STATE_INVALID");
        f.jdbc.update("DELETE FROM data_nas_copy_cleanup_items WHERE item_sequence=2");
        f.jdbc.update("UPDATE data_nas_copy_cleanup_plans SET status='UNKNOWN_PRIVATE_STATE'");
        assertThatThrownBy(() -> f.reader.summary(1, f.plan)).hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_STATE_INVALID");
        assertThatThrownBy(() -> f.reader.items(1, f.plan, null, 1)).hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_STATE_INVALID");
    }

    @Test
    void corruptedPublicMetadataAndReasonsFailClosedWithoutEchoingValues() {
        var f = fixture();
        f.item(1, "RETAINED", "NAS_COPY_REFERENCE_PRESENT", null);
        assertThat(f.reader.items(1, f.plan, null, 1).getFirst().sizeBytes()).isNull();
        for (String reason : new String[] {"s3://private-locator/key", "NAS_COPY_UNKNOWN_PRIVATE_CODE", "NAS_COPY_REFERENCE_PRESENT\n"}) {
            f.jdbc.update("UPDATE data_nas_copy_cleanup_items SET reason_code=?", reason);
            assertThatThrownBy(() -> f.reader.items(1, f.plan, null, 1))
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_READ_INVALID").hasNoCause();
        }
        f.jdbc.update("UPDATE data_nas_copy_cleanup_items SET reason_code=NULL,item_handle='nci_bad'");
        assertThatThrownBy(() -> f.reader.items(1, f.plan, null, 1))
            .hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_READ_INVALID").hasNoCause();
        f.jdbc.update("UPDATE data_nas_copy_cleanup_plans SET manifest_digest='private-locator'");
        assertThatThrownBy(() -> f.reader.summary(1, f.plan)).hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_READ_INVALID");
    }

    @Test
    void invalidTimesAndNegativeSizesAreRejected() {
        var f = fixture();
        f.item(1, "READY", null, -1L);
        assertThatThrownBy(() -> f.reader.items(1, f.plan, null, 1)).hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_READ_INVALID");
        f.jdbc.update("UPDATE data_nas_copy_cleanup_items SET size_bytes=0,item_sequence=0");
        assertThatThrownBy(() -> f.reader.summary(1, f.plan)).hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_READ_INVALID");
        assertThatThrownBy(() -> f.reader.items(1, f.plan, null, 1)).hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_READ_INVALID");
        f.jdbc.update("UPDATE data_nas_copy_cleanup_plans SET expires_at=?", Timestamp.from(NOW.minusSeconds(7200)));
        assertThatThrownBy(() -> f.reader.summary(1, f.plan)).hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_READ_INVALID");
    }

    @Test
    void foreignProjectOrDifferentFileBindingCannotLeakThroughAnOwnedPlan() {
        var f = fixture();
        f.item(1, "READY", null, 42L);
        f.jdbc.update("UPDATE data_nas_copy_cleanup_items SET file_id=222,source_binding_id=444");
        assertNotFound(f, 1, f.plan);
        f.jdbc.update("UPDATE data_nas_copy_cleanup_items SET file_id=111,source_binding_id=555");
        assertNotFound(f, 1, f.plan);
    }

    @Test
    void readsUseAnIndependentReadOnlyRepeatableReadSnapshotAndResumeTheCaller() {
        var f = fixture();
        f.item(1, "READY", null, 42L);
        var outer = new TransactionTemplate(new DataSourceTransactionManager(f.source));
        outer.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        outer.executeWithoutResult(status -> {
            f.reader.summary(1, f.plan);
            f.reader.items(1, f.plan, null, 1);
            assertThat(TransactionSynchronizationManager.isCurrentTransactionReadOnly()).isFalse();
            assertThat(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()).isEqualTo(Connection.TRANSACTION_READ_COMMITTED);
        });
        assertThat(f.guarded.queries).isGreaterThanOrEqualTo(4);
    }

    private static void assertNotFound(Fixture f, long project, String plan) {
        assertThatThrownBy(() -> f.reader.summary(project, plan)).hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_NOT_FOUND").hasNoCause();
        assertThatThrownBy(() -> f.reader.items(project, plan, null, 1)).hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_NOT_FOUND").hasNoCause();
    }

    private static Fixture fixture() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:copy-reader-" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(source);
        jdbc.execute("CREATE TABLE data_file_resources(id BIGINT PRIMARY KEY,project_id BIGINT)");
        jdbc.execute("CREATE TABLE data_file_source_bindings(id BIGINT PRIMARY KEY,project_id BIGINT,file_id BIGINT)");
        jdbc.update("INSERT INTO data_file_resources VALUES (111,1),(112,1),(222,2)");
        jdbc.update("INSERT INTO data_file_source_bindings VALUES (333,1,111),(444,2,222),(555,1,112)");
        jdbc.execute("""
            CREATE TABLE data_nas_copy_cleanup_plans(plan_handle VARCHAR(80) PRIMARY KEY,project_id BIGINT,
              status VARCHAR(80),manifest_digest VARCHAR(128),row_version BIGINT,cutoff_at TIMESTAMP(6),
              expires_at TIMESTAMP(6),max_delete_bytes BIGINT,execution_token_digest VARCHAR(128))
            """);
        jdbc.execute("""
            CREATE TABLE data_nas_copy_cleanup_items(item_handle VARCHAR(80) PRIMARY KEY,plan_handle VARCHAR(80),
              item_sequence BIGINT,status VARCHAR(80),reason_code VARCHAR(128),size_bytes BIGINT,row_version BIGINT,
              storage_object_id BIGINT,file_id BIGINT,source_binding_id BIGINT,bucket VARCHAR(255),object_key VARCHAR(255),
              physical_version VARCHAR(128),source_uri_digest VARCHAR(128),lease_token_digest VARCHAR(128),
              UNIQUE(plan_handle,item_sequence))
            """);
        String plan = "ncp_" + UUID.randomUUID();
        jdbc.update("INSERT INTO data_nas_copy_cleanup_plans VALUES (?,1,'DRAFT',?,1,?,?,10000,'private-token')",
            plan, MANIFEST, Timestamp.from(NOW.minusSeconds(3600)), Timestamp.from(NOW.plusSeconds(3600)));
        var guarded = new GuardedJdbc(source);
        var reader = new JdbcNasCopyCleanupPlanReader(guarded, Clock.fixed(NOW, ZoneOffset.UTC));
        return new Fixture(source, jdbc, guarded, reader, plan);
    }

    private record Fixture(DriverManagerDataSource source, JdbcTemplate jdbc, GuardedJdbc guarded,
        JdbcNasCopyCleanupPlanReader reader, String plan) {
        String item(long sequence, String status, String reason, Long size) {
            String handle = "nci_" + UUID.randomUUID();
            jdbc.update("INSERT INTO data_nas_copy_cleanup_items VALUES (?,?,?,?,?,?,1,870001,111,333,'private-bucket','private-key','private-version','private-locator','private-token')",
                handle, plan, sequence, status, reason, size);
            return handle;
        }
    }

    private static final class GuardedJdbc extends NamedParameterJdbcTemplate {
        int queries;
        GuardedJdbc(DriverManagerDataSource source) { super(source); }
        @Override public List<Map<String, Object>> queryForList(String sql, SqlParameterSource parameters) {
            queries++;
            assertThat(sql.stripLeading()).startsWith("SELECT");
            assertThat(sql).doesNotContain("SELECT *", "FOR UPDATE", "FOR SHARE", "LOCK IN SHARE MODE");
            assertThat(sql).contains("project_id=:project", "plan_handle=:plan");
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            assertThat(TransactionSynchronizationManager.isCurrentTransactionReadOnly()).isTrue();
            assertThat(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()).isEqualTo(Connection.TRANSACTION_REPEATABLE_READ);
            getJdbcTemplate().execute((ConnectionCallback<Void>) connection -> {
                assertThat(connection.getAutoCommit()).isFalse();
                assertThat(connection.getTransactionIsolation()).isEqualTo(Connection.TRANSACTION_REPEATABLE_READ);
                return null;
            });
            return super.queryForList(sql, parameters);
        }
    }
}
