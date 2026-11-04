package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;

import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupPlanWriter.Request;
import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupPlanWriter.Snapshot;
import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupPlanWriter.ItemInput;
import com.zhuoyu.delivery.datasteward.storage.cleanup.JdbcNasCopyCleanupPlanWriter.RetainedRef;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupNasProofService.VerifiedNasProof;
import com.zhuoyu.delivery.datasteward.storage.cleanup.NasCopyCleanupObjectPort.Target;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

class JdbcNasCopyCleanupPlanWriterTest {
    private static final Instant NOW = Instant.parse("2026-11-03T12:00:00Z");
    private static final Instant OLD = NOW.minusSeconds(3600);
    private static final Instant CUTOFF = NOW.minusSeconds(60);
    private static final String CHECKSUM = "a".repeat(64);

    @Test
    void createsOneImmutableDraftWithExactExpiryAndSameTransactionAudit() {
        try (var f = new Fixture()) {
            var created = f.transaction.execute(status -> f.writer.create(f.request(), receipt -> {
                assertThat(f.sql.queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_items", Long.class)).isEqualTo(1);
                f.sql.update("INSERT INTO owned_audit VALUES (?)", receipt.planHandle());
            }));
            assertThat(created.status()).isEqualTo("DRAFT");
            assertThat(created.replayed()).isFalse();
            assertThat(created.expiresAt()).isEqualTo(NOW.plusSeconds(86400));
            assertThat(created.itemCount()).isEqualTo(1);
            assertThat(created.totalBytes()).isEqualTo(3);
            assertThat(f.sql.queryForObject("SELECT COUNT(*) FROM owned_audit", Long.class)).isEqualTo(1);
            assertThat(f.sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_items"))
                .containsEntry("storage_object_id", 11L).containsEntry("file_id", 9L)
                .containsEntry("source_binding_id", 13L).containsEntry("status", "READY")
                .containsEntry("object_key", "目录/中文.txt");
            verify(f.proof, org.mockito.Mockito.atLeastOnce()).requireDatabaseSnapshotCurrent();
            verify(f.proof, never()).requireCurrentSource();
        }
    }

    @Test
    void aChangedSnapshotBeforeReturnRollsBackPlanItemsAndAudit() {
        try (var f = new Fixture()) {
            assertThatThrownBy(() -> f.transaction.execute(status -> f.writer.create(f.request(), receipt -> {
                f.sql.update("INSERT INTO owned_audit VALUES (?)", receipt.planHandle());
                f.sql.update("UPDATE data_storage_objects SET object_version='changed' WHERE id=11");
            }))).hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_SNAPSHOT_CHANGED").hasNoCause();
            assertThat(f.sql.queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_plans", Long.class)).isZero();
            assertThat(f.sql.queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_items", Long.class)).isZero();
            assertThat(f.sql.queryForObject("SELECT COUNT(*) FROM owned_audit", Long.class)).isZero();
        }
    }

    @Test
    void exactReplayKeepsOriginalPlanExpiryAndDoesNotAuditAgain() {
        try (var f = new Fixture()) {
            Request request = f.request();
            var first = f.create(request);
            f.clock.value = NOW.plusSeconds(172800);
            when(f.proof.observedAt()).thenReturn(f.clock.value.minusSeconds(1));
            var replay = f.create(f.request());
            assertThat(replay.replayed()).isTrue();
            assertThat(replay.planHandle()).isEqualTo(first.planHandle());
            assertThat(replay.manifestDigest()).isEqualTo(first.manifestDigest());
            assertThat(replay.expiresAt()).isEqualTo(first.expiresAt());
            assertThat(f.count("data_nas_copy_cleanup_plans")).isEqualTo(1);
            assertThat(f.count("data_nas_copy_cleanup_items")).isEqualTo(1);
            assertThat(f.count("owned_audit")).isEqualTo(1);
        }
    }

    @Test
    void freshProofOneSecondLaterReplaysTheOriginalManifestWithoutRewritingSnapshots() {
        try (var f = new Fixture()) {
            var first = f.create(f.request());
            var stored = f.sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_items");
            f.clock.value = NOW.plusSeconds(1);
            var renewed = mock(VerifiedNasProof.class);
            when(renewed.sourceBindingId()).thenReturn(13L);
            when(renewed.sourceRowVersion()).thenReturn(2L);
            when(renewed.sourceMtimeMillis()).thenReturn(1000L);
            when(renewed.sizeBytes()).thenReturn(3L);
            when(renewed.checksum()).thenReturn(CHECKSUM);
            when(renewed.sourceLocatorDigest()).thenReturn(digest("/synthetic/other.txt"));
            when(renewed.observedAt()).thenReturn(NOW);
            var original = f.item();
            var fresh = new Snapshot(original.fileId(), original.sourceBindingId(), original.sourceRowVersion(),
                original.sourceMtimeMillis(), original.sourceUriDigest(), original.sourcePathDigest(), renewed.observedAt(),
                original.target(), original.objectCreatedAt(), original.objectUpdatedAt(), original.providerDigest(),
                original.state(), original.reasonCode(), renewed);
            var replay = f.create(f.request(7, 1, "f".repeat(64), 3, List.of(fresh)));
            assertThat(replay.replayed()).isTrue();
            assertThat(replay.planHandle()).isEqualTo(first.planHandle());
            assertThat(replay.manifestDigest()).isEqualTo(first.manifestDigest());
            assertThat(replay.expiresAt()).isEqualTo(first.expiresAt());
            assertThat(f.sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_items")).isEqualTo(stored);
            assertThat(f.count("owned_audit")).isEqualTo(1);
            verify(renewed, never()).requireCurrentSource();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"FILE", "SOURCE"})
    void replayCannotReturnAScopedPlanAfterItsFileOrBindingMovedProjects(String owner) {
        try (var f = new Fixture()) {
            f.create(f.request());
            if (owner.equals("FILE")) f.sql.update("UPDATE data_file_resources SET project_id=8 WHERE id=9");
            else f.sql.update("UPDATE data_file_source_bindings SET project_id=8 WHERE id=13");
            assertThatThrownBy(() -> f.create(f.request())).hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_SCOPE_INVALID");
            assertThat(f.count("data_nas_copy_cleanup_plans")).isEqualTo(1);
            assertThat(f.count("owned_audit")).isEqualTo(1);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"REQUEST", "MANIFEST", "SAVED_ITEM"})
    void sameIdempotencyNeverAcceptsAnotherRequestOrManifest(String kind) {
        try (var f = new Fixture()) {
            f.create(f.request());
            Request next = f.request();
            if (kind.equals("REQUEST")) next = f.request(7, 1, "f".repeat(64), 4, List.of(f.item()));
            if (kind.equals("MANIFEST")) next = f.request(7, 1, "f".repeat(64), 3,
                List.of(copy(f.item(), f.item().target(), NasCopyCleanupPolicy.ItemState.READY, null, f.proof, "d".repeat(64))));
            if (kind.equals("SAVED_ITEM")) f.sql.update("UPDATE data_nas_copy_cleanup_items SET snapshot_digest=?", "d".repeat(64));
            Request supplied = next;
            assertThatThrownBy(() -> f.create(supplied)).hasFieldOrPropertyWithValue("code",
                kind.equals("SAVED_ITEM") ? "NAS_COPY_PLAN_SNAPSHOT_CHANGED" : "NAS_COPY_IDEMPOTENCY_CONFLICT").hasNoCause();
            assertThat(f.count("data_nas_copy_cleanup_plans")).isEqualTo(1);
            assertThat(f.count("owned_audit")).isEqualTo(1);
        }
    }

    @Test
    void creatorAndProjectAreSeparateIdempotencyScopesAndCannotBorrowObjects() {
        try (var f = new Fixture()) {
            var first = f.create(f.request());
            var creatorItem = f.candidate(7, 98, 112, 110, "creator-two.txt");
            var anotherCreator = f.create(f.request(7, 2, "f".repeat(64), 3, List.of(creatorItem)));
            assertThat(anotherCreator.planHandle()).isNotEqualTo(first.planHandle());
            assertThat(anotherCreator.manifestDigest()).isNotEqualTo(first.manifestDigest());
            assertThatThrownBy(() -> f.create(f.request(8, 1, "f".repeat(64), 3, List.of(f.item()))))
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_SCOPE_INVALID");
            var other = f.candidate(8, 99, 113, 111, "other-project.txt");
            var otherProject = f.create(f.request(8, 1, "f".repeat(64), 3, List.of(other)));
            assertThat(otherProject.planHandle()).isNotIn(first.planHandle(), anotherCreator.planHandle());
            assertThat(f.count("data_nas_copy_cleanup_plans")).isEqualTo(3);
        }
    }

    @Test
    void tenConnectionsWithOneIdempotencyCreateExactlyOnePlanItemAndAudit() throws Exception {
        try (var f = new Fixture()) {
            var pool = Executors.newFixedThreadPool(10);
            var ready = new CountDownLatch(10);
            var start = new CountDownLatch(1);
            try {
                var futures = new ArrayList<java.util.concurrent.Future<JdbcNasCopyCleanupPlanWriter.Created>>();
                Request request = f.request();
                for (int i = 0; i < 10; i++) futures.add(pool.submit(() -> {
                    ready.countDown();
                    assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                    return f.create(request);
                }));
                assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
                start.countDown();
                var replies = new ArrayList<JdbcNasCopyCleanupPlanWriter.Created>();
                for (var future : futures) replies.add(future.get(15, TimeUnit.SECONDS));
                assertThat(replies.stream().map(JdbcNasCopyCleanupPlanWriter.Created::planHandle).distinct().count()).isEqualTo(1);
                assertThat(replies.stream().filter(reply -> !reply.replayed()).count()).isEqualTo(1);
                assertThat(f.count("data_nas_copy_cleanup_plans")).isEqualTo(1);
                assertThat(f.count("data_nas_copy_cleanup_items")).isEqualTo(1);
                assertThat(f.count("owned_audit")).isEqualTo(1);
                // The fixture's real UNIQUE constraint independently rejects a second scoped key.
                assertThatThrownBy(() -> f.sql.update("""
                    INSERT INTO data_nas_copy_cleanup_plans
                    SELECT ?,project_id,requested_by,idempotency_digest,request_digest,manifest_digest,cutoff_at,
                        expires_at,max_delete_bytes,status,row_version,created_at,updated_at
                    FROM data_nas_copy_cleanup_plans
                    """, "ncp_" + UUID.randomUUID())).isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
            } finally {
                start.countDown(); pool.shutdownNow();
                assertThat(pool.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
            }
        }
    }

    @Test
    void anotherIdempotencyCannotAddASecondReferenceToTheOriginalReadyKey() {
        try (var f = new Fixture()) {
            var original = f.create(f.request());
            var planBefore = f.sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_plans WHERE plan_handle=?", original.planHandle());
            var itemBefore = f.sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_items WHERE plan_handle=?", original.planHandle());
            var second = f.request(7, 1, "d".repeat(64), 3, List.of(f.item()));
            assertThatThrownBy(() -> f.create(second)).hasFieldOrPropertyWithValue("code", "NAS_COPY_IDEMPOTENCY_CONFLICT").hasNoCause();
            assertThat(f.count("data_nas_copy_cleanup_plans")).isEqualTo(1);
            assertThat(f.count("data_nas_copy_cleanup_items")).isEqualTo(1);
            assertThat(f.count("owned_audit")).isEqualTo(1);
            assertThat(f.sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_plans WHERE plan_handle=?", original.planHandle())).isEqualTo(planBefore);
            assertThat(f.sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_items WHERE plan_handle=?", original.planHandle())).isEqualTo(itemBefore);
            assertThat(f.create(f.request()).planHandle()).isEqualTo(original.planHandle());
        }
    }

    @Test
    void aNoIntentRetainedSnapshotCanBeReevaluatedWithoutChangingItsHistory() {
        try (var f = new Fixture()) {
            f.sql.update("UPDATE data_storage_objects SET object_version=NULL WHERE id=11");
            var retained = f.create(f.request(7, 1, "f".repeat(64), 3,
                List.of(new RetainedRef(11, "NAS_COPY_EXACT_VERSION_REQUIRED"))));
            var history = f.sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_items WHERE plan_handle=?", retained.planHandle());
            f.sql.update("UPDATE data_storage_objects SET object_version='physical-version' WHERE id=11");
            var current = f.create(f.request(7, 1, "d".repeat(64), 3, List.of(f.item())));
            assertThat(current.planHandle()).isNotEqualTo(retained.planHandle());
            assertThat(f.sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_items WHERE plan_handle=?", retained.planHandle()))
                .isEqualTo(history);
            assertThat(f.sql.queryForObject("SELECT status FROM data_nas_copy_cleanup_items WHERE plan_handle=?", String.class,
                current.planHandle())).isEqualTo("READY");
            assertThat(f.count("owned_audit")).isEqualTo(2);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"intent_digest", "lease_epoch", "lease_token_digest", "lease_expires_at",
        "delete_submitted", "delete_acknowledged", "absence_confirmed_at"})
    void aRetainedRowWithAnyExecutionEvidenceStillBlocksAnotherGeneration(String field) {
        try (var f = new Fixture()) {
            var retained = f.create(f.request(7, 1, "f".repeat(64), 3,
                List.of(new RetainedRef(11, "NAS_COPY_SOURCE_PROOF_REQUIRED"))));
            Object value = switch (field) {
                case "intent_digest", "lease_token_digest" -> "b".repeat(64);
                case "lease_expires_at", "absence_confirmed_at" -> Timestamp.from(NOW);
                default -> 1;
            };
            f.sql.update("UPDATE data_nas_copy_cleanup_items SET " + field + "=? WHERE plan_handle=?", value, retained.planHandle());
            assertThatThrownBy(() -> f.create(f.request(7, 1, "d".repeat(64), 3, List.of(f.item()))))
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_IDEMPOTENCY_CONFLICT");
            assertThat(f.count("data_nas_copy_cleanup_plans")).isEqualTo(1);
            assertThat(f.count("owned_audit")).isEqualTo(1);
        }
    }

    @Test
    void tenDifferentIdempotenciesForOneKeyCreateAtMostOnePlan() throws Exception {
        try (var f = new Fixture()) {
            var start = new CountDownLatch(1);
            var ready = new CountDownLatch(10);
            var pool = Executors.newFixedThreadPool(10);
            try {
                var attempts = new ArrayList<java.util.concurrent.Future<JdbcNasCopyCleanupPlanWriter.Created>>();
                for (int index = 0; index < 10; index++) {
                    String idempotency = digest("different-request-" + index);
                    attempts.add(pool.submit(() -> {
                        ready.countDown(); assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                        try { return f.create(f.request(7, 1, idempotency, 3, List.of(f.item()))); }
                        catch (com.zhuoyu.delivery.shared.exception.BusinessException conflict) {
                            assertThat(conflict.getCode()).isEqualTo("NAS_COPY_IDEMPOTENCY_CONFLICT");
                            return null;
                        }
                    }));
                }
                assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue(); start.countDown();
                int admitted = 0;
                for (var attempt : attempts) if (attempt.get(15, TimeUnit.SECONDS) != null) admitted++;
                assertThat(admitted).isEqualTo(1);
                assertThat(f.count("data_nas_copy_cleanup_plans")).isEqualTo(1);
                assertThat(f.count("data_nas_copy_cleanup_items")).isEqualTo(1);
                assertThat(f.count("owned_audit")).isEqualTo(1);
            } finally {
                start.countDown(); pool.shutdownNow(); assertThat(pool.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
            }
        }
    }

    @Test
    void anExpiredPlanStillBlocksNewReferencesUntilControlledReplanningExists() {
        try (var f = new Fixture()) {
            var original = f.create(f.request());
            f.clock.value = NOW.plusSeconds(172800);
            when(f.proof.observedAt()).thenReturn(f.clock.value.minusSeconds(1));
            assertThatThrownBy(() -> f.create(f.request(7, 1, "d".repeat(64), 3, List.of(f.item()))))
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_IDEMPOTENCY_CONFLICT");
            var replay = f.create(f.request());
            assertThat(replay.planHandle()).isEqualTo(original.planHandle());
            assertThat(replay.expiresAt()).isEqualTo(original.expiresAt());
            assertThat(f.count("data_nas_copy_cleanup_items")).isEqualTo(1);
        }
    }

    @Test
    void caughtAuditFailureStillMakesTheActualOuterTransactionRollbackOnly() {
        try (var f = new Fixture()) {
            assertThatThrownBy(() -> f.transaction.execute(status -> {
                assertThatThrownBy(() -> f.writer.create(f.request(), receipt -> {
                    f.sql.update("INSERT INTO owned_audit VALUES (?)", receipt.planHandle());
                    throw new IllegalStateException("private-bucket/目录/中文.txt");
                })).hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_WRITE_UNAVAILABLE")
                    .hasNoCause().hasMessageNotContaining("private-bucket");
                return null;
            })).isInstanceOf(UnexpectedRollbackException.class);
            for (String table : List.of("data_nas_copy_cleanup_plans", "data_nas_copy_cleanup_items", "owned_audit", "data_nas_copy_key_fences")) {
                assertThat(f.count(table)).isZero();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"NO_TRANSACTION", "REPEATABLE_READ", "READ_ONLY", "OTHER_MANAGER_SYNC_ONLY"})
    void onlyAnActualWritableReadCommittedTransactionOnThisDataSourceCanCreate(String kind) {
        try (var f = new Fixture()) {
            if (kind.equals("NO_TRANSACTION")) {
                assertThatThrownBy(() -> f.writer.create(f.request(), receipt -> { }))
                    .hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_TRANSACTION_REQUIRED");
            } else {
                TransactionTemplate transaction = f.transaction;
                if (kind.equals("OTHER_MANAGER_SYNC_ONLY")) {
                    var other = new DriverManagerDataSource("jdbc:h2:mem:writer_other_" + UUID.randomUUID(), "sa", "");
                    transaction = new TransactionTemplate(new DataSourceTransactionManager(other));
                    transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
                } else if (kind.equals("REPEATABLE_READ")) transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
                else transaction.setReadOnly(true);
                transaction.execute(status -> {
                    // Natural synchronization-only holder, no reflection or fabricated transaction flags.
                    if (kind.equals("OTHER_MANAGER_SYNC_ONLY")) {
                        var bound = DataSourceUtils.getConnection(f.source);
                        try { bound.setAutoCommit(false); bound.setTransactionIsolation(java.sql.Connection.TRANSACTION_READ_COMMITTED); }
                        catch (java.sql.SQLException failure) { throw new AssertionError(failure); }
                        DataSourceUtils.releaseConnection(bound, f.source);
                    }
                    assertThatThrownBy(() -> f.writer.create(f.request(), receipt -> { }))
                        .hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_TRANSACTION_REQUIRED");
                    return null;
                });
            }
            assertThat(f.count("data_nas_copy_cleanup_plans")).isZero();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"SOURCE_VERSION", "SOURCE_LOCATOR", "SOURCE_PROVIDER", "SOURCE_CHECKSUM", "SOURCE_PROJECT",
        "FILE_PROJECT", "FILE_DELETED", "PROJECT_INACTIVE", "OBJECT_VERSION", "OBJECT_KEY", "OBJECT_SIZE",
        "OBJECT_DELETED", "OBJECT_UPDATED", "FOREIGN_TASK", "FOREIGN_HISTORY", "NO_OWNER"})
    void currentRereadsRejectDriftAndEveryForeignHistoricalOwner(String change) {
        try (var f = new Fixture()) {
            switch (change) {
                case "SOURCE_VERSION" -> f.sql.update("UPDATE data_file_source_bindings SET row_version=3");
                case "SOURCE_LOCATOR" -> f.sql.update("UPDATE data_file_source_bindings SET source_locator='/changed'");
                case "SOURCE_PROVIDER" -> f.sql.update("UPDATE data_file_source_bindings SET source_provider='MINIO'");
                case "SOURCE_CHECKSUM" -> f.sql.update("UPDATE data_file_source_bindings SET checksum=?", "d".repeat(64));
                case "SOURCE_PROJECT" -> f.sql.update("UPDATE data_file_source_bindings SET project_id=8");
                case "FILE_PROJECT" -> f.sql.update("UPDATE data_file_resources SET project_id=8");
                case "FILE_DELETED" -> f.sql.update("UPDATE data_file_resources SET deleted=1");
                case "PROJECT_INACTIVE" -> f.sql.update("UPDATE core_projects SET status='ARCHIVED' WHERE id=7");
                case "OBJECT_VERSION" -> f.sql.update("UPDATE data_storage_objects SET object_version='changed'");
                case "OBJECT_KEY" -> f.sql.update("UPDATE data_storage_objects SET object_key='目录/中文.TXT'");
                case "OBJECT_SIZE" -> f.sql.update("UPDATE data_storage_objects SET size_bytes=4");
                case "OBJECT_DELETED" -> f.sql.update("UPDATE data_storage_objects SET deleted=1,delete_token=id");
                case "OBJECT_UPDATED" -> f.sql.update("UPDATE data_storage_objects SET updated_at=?", Timestamp.from(NOW));
                case "FOREIGN_TASK" -> f.sql.update("INSERT INTO data_object_migration_tasks VALUES (18,8,99,11)");
                case "FOREIGN_HISTORY" -> {
                    f.sql.update("INSERT INTO data_file_resources VALUES (99,8,?,1,NULL)", CHECKSUM);
                    f.sql.update("INSERT INTO data_file_object_versions VALUES (18,99,11)");
                }
                case "NO_OWNER" -> f.sql.update("DELETE FROM data_object_migration_tasks");
                default -> throw new AssertionError();
            }
            assertThatThrownBy(() -> f.create(f.request())).isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class).hasNoCause();
            assertThat(f.count("data_nas_copy_cleanup_plans")).isZero();
            assertThat(f.count("data_nas_copy_cleanup_items")).isZero();
            assertThat(f.count("owned_audit")).isZero();
        }
    }

    @Test
    void oneHundredSnapshotsAreCanonicalAndInputOrderCannotChangeTheManifest() {
        try (var f = new Fixture()) {
            var items = new ArrayList<Snapshot>();
            for (int index = 0; index < 100; index++) items.add(f.candidate(7, 1000 + index, 2000 + index, 3000 + index, "批次/" + index + ".txt"));
            Request request = f.request(7, 1, "f".repeat(64), 300, items);
            var first = f.create(request);
            java.util.Collections.reverse(items);
            var replay = f.create(f.request(7, 1, "f".repeat(64), 300, items));
            assertThat(first.itemCount()).isEqualTo(100);
            assertThat(first.totalBytes()).isEqualTo(300);
            assertThat(replay.replayed()).isTrue();
            assertThat(replay.manifestDigest()).isEqualTo(first.manifestDigest());
            assertThat(f.count("data_nas_copy_cleanup_items")).isEqualTo(100);
            assertThatThrownBy(() -> request.items().clear()).isInstanceOf(UnsupportedOperationException.class);
            assertThat(request.items().getFirst().storageObjectId()).isEqualTo(3000);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"EMPTY", "OVER_100", "DUPLICATE", "OVER_BYTES", "OVERFLOW", "FUTURE_CUTOFF", "BAD_IDEMPOTENCY", "BAD_REQUEST"})
    void boundedScopeAndExactRequestDigestsAreCheckedBeforeAnyWrite(String change) {
        try (var f = new Fixture()) {
            var base = f.request();
            List<? extends ItemInput> items = base.items();
            long max = 3;
            Instant cutoff = CUTOFF;
            String idempotency = base.idempotencyDigest(), request = base.requestDigest();
            switch (change) {
                case "EMPTY" -> items = List.of();
                case "OVER_100" -> items = java.util.Collections.nCopies(101, f.item());
                case "DUPLICATE" -> items = List.of(f.item(), f.item());
                case "OVER_BYTES" -> max = 2;
                case "OVERFLOW" -> {
                    max = Long.MAX_VALUE;
                    items = List.of(copy(f.item(), new Target(11, "MINIO", "private-bucket", "one.txt", "v1", "etag", CHECKSUM, Long.MAX_VALUE),
                        NasCopyCleanupPolicy.ItemState.READY, null, f.proof, "e".repeat(64)),
                        copy(f.item(), new Target(12, "MINIO", "private-bucket", "two.txt", "v2", "etag", CHECKSUM, 1),
                            NasCopyCleanupPolicy.ItemState.READY, null, f.proof, "e".repeat(64)));
                }
                case "FUTURE_CUTOFF" -> cutoff = NOW.plusSeconds(1);
                case "BAD_IDEMPOTENCY" -> idempotency = "caller-key-not-digest";
                case "BAD_REQUEST" -> request = "0".repeat(64);
                default -> throw new AssertionError();
            }
            var supplied = new Request(7, 1, idempotency, request, cutoff, max, items);
            assertThatThrownBy(() -> f.create(supplied)).hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_CREATE_INVALID");
            assertThat(f.count("data_nas_copy_cleanup_plans")).isZero();
            assertThat(f.count("data_nas_copy_key_fences")).isZero();
        }
    }

    @Test
    void callerChecksumWithoutThePrivateProofCannotBecomeReadyButRetainedMetadataCanBeSaved() {
        try (var f = new Fixture()) {
            var unproved = copy(f.item(), f.item().target(), NasCopyCleanupPolicy.ItemState.READY, null, null, "e".repeat(64));
            assertThatThrownBy(() -> f.create(f.request(7, 1, "f".repeat(64), 3, List.of(unproved))))
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_CREATE_INVALID");
            var retained = new RetainedRef(11, "NAS_COPY_SOURCE_PROOF_REQUIRED");
            var created = f.create(f.request(7, 1, "f".repeat(64), 3, List.of(retained)));
            assertThat(created.status()).isEqualTo("DRAFT");
            assertThat(f.sql.queryForObject("SELECT status FROM data_nas_copy_cleanup_items", String.class)).isEqualTo("RETAINED");
            assertThat(f.sql.queryForObject("SELECT reason_code FROM data_nas_copy_cleanup_items", String.class)).isEqualTo("NAS_COPY_SOURCE_PROOF_REQUIRED");
            verify(f.proof, never()).requireDatabaseSnapshotCurrent();
            verify(f.proof, never()).requireCurrentSource();
        }
    }

    @Test
    void unprovedObjectWithoutSqlExactVersionMustPersistAsRetainedWithoutCreatingADeleteTarget() {
        try (var f = new Fixture()) {
            assertThatThrownBy(() -> new Target(11, "MINIO", "private-bucket", "目录/中文.txt", null, "etag-one", CHECKSUM, 3))
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_EXACT_VERSION_REQUIRED");
            f.sql.update("UPDATE data_storage_objects SET object_version=NULL WHERE id=11");
            var retained = new RetainedRef(11, "NAS_COPY_SOURCE_PROOF_REQUIRED");
            JdbcNasCopyCleanupPlanWriter.Created created;
            try { created = f.create(f.request(7, 1, "f".repeat(64), 3, List.of(retained))); }
            catch (com.zhuoyu.delivery.shared.exception.BusinessException rejected) {
                throw new AssertionError("Metadata-only retained persistence rejected: " + rejected.getCode(), rejected);
            }
            assertThat(created.status()).isEqualTo("DRAFT");
            var row = f.sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_items WHERE plan_handle=?", created.planHandle());
            assertThat(row).containsEntry("storage_object_id", 11L).containsEntry("status", "RETAINED")
                .containsEntry("reason_code", "NAS_COPY_SOURCE_PROOF_REQUIRED")
                .containsEntry("physical_version", null).containsEntry("source_observed_at", null);
            verify(f.proof, never()).requireDatabaseSnapshotCurrent();
            verify(f.proof, never()).requireCurrentSource();
        }
    }

    @Test
    void nullableRetainedMetadataIsServerReadAndReaderOnlyReturnsSafeFields() throws Exception {
        try (var f = new Fixture()) {
            f.sql.update("UPDATE data_storage_objects SET object_version=NULL,size_bytes=NULL WHERE id=11");
            f.sql.update("DELETE FROM data_file_source_bindings WHERE id=13");
            var ref = new RetainedRef(11, "NAS_COPY_EXACT_VERSION_REQUIRED");
            var created = f.create(f.request(7, 1, "f".repeat(64), 1, List.of(ref)));
            assertThat(created.totalBytes()).isZero();
            var row = f.sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_items");
            assertThat(row).containsEntry("provider", "MINIO").containsEntry("object_key", "目录/中文.txt")
                .containsEntry("physical_version", null).containsEntry("source_binding_id", null)
                .containsEntry("source_row_version", null).containsEntry("source_observed_at", null)
                .containsEntry("provider_digest", null).containsEntry("size_bytes", null).containsEntry("physical_digest", null);
            assertThat(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(ref)).isEqualTo("{}");
            var reader = new JdbcNasCopyCleanupPlanReader(f.jdbc, f.clock);
            var page = reader.items(7, created.planHandle(), null, 10);
            assertThat(page).hasSize(1);
            assertThat(page.getFirst().status()).isEqualTo("RETAINED");
            assertThat(page.getFirst().reasonCode()).isEqualTo("NAS_COPY_EXACT_VERSION_REQUIRED");
            assertThat(page.getFirst().sizeBytes()).isNull();
            assertThat(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(page))
                .doesNotContain("private-bucket", "中文", "objectKey", "sourceUri");
        }
    }

    @Test
    void mixedReadyAndRetainedItemsOnlyBudgetReadyBytesAndFreezeEachState() {
        try (var f = new Fixture()) {
            var other = f.candidate(7, 98, 112, 110, "retained.txt");
            f.sql.update("UPDATE data_storage_objects SET object_version=NULL,size_bytes=NULL WHERE id=110");
            f.sql.update("DELETE FROM data_file_source_bindings WHERE id=112");
            var created = f.create(f.request(7, 1, "f".repeat(64), 3,
                List.of(f.item(), new RetainedRef(other.target().storageObjectId(), "NAS_COPY_SOURCE_PROOF_REQUIRED"))));
            assertThat(created.itemCount()).isEqualTo(2);
            assertThat(created.totalBytes()).isEqualTo(3);
            assertThat(f.sql.queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_items WHERE status='READY'", Long.class)).isEqualTo(1);
            assertThat(f.sql.queryForObject("SELECT COUNT(*) FROM data_nas_copy_cleanup_items WHERE status='RETAINED' AND physical_version IS NULL", Long.class)).isEqualTo(1);
        }
    }

    @Test
    void anotherRetainedReferenceCannotPoisonAnExistingReadyPlan() {
        try (var f = new Fixture()) {
            var ready = f.create(f.request());
            var before = f.sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_items WHERE plan_handle=?", ready.planHandle());
            assertThatThrownBy(() -> f.create(f.request(7, 1, "d".repeat(64), 3,
                List.of(new RetainedRef(11, "NAS_COPY_SOURCE_PROOF_REQUIRED")))))
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_IDEMPOTENCY_CONFLICT");
            assertThat(f.count("data_nas_copy_cleanup_plans")).isEqualTo(1);
            assertThat(f.count("data_nas_copy_cleanup_items")).isEqualTo(1);
            assertThat(f.sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_items WHERE plan_handle=?", ready.planHandle())).isEqualTo(before);
            assertThat(f.create(f.request()).planHandle()).isEqualTo(ready.planHandle());
        }
    }

    @Test
    void differentChinesePhysicalKeysDoNotBlockAnotherProject() {
        try (var f = new Fixture()) {
            var a = f.candidate(7, 98, 112, 110, "目录/共同前缀-A.txt");
            var b = f.candidate(8, 99, 113, 111, "目录/共同前缀-B.txt");
            var first = f.create(f.request(7, 1, "f".repeat(64), 3, List.of(a)));
            var second = f.create(f.request(8, 1, "f".repeat(64), 3, List.of(b)));
            assertThat(second.planHandle()).isNotEqualTo(first.planHandle());
            assertThat(f.count("data_nas_copy_cleanup_plans")).isEqualTo(2);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"BORROW_PROJECT", "FOREIGN_TASK", "FOREIGN_HISTORY", "FOREIGN_SOURCE", "NO_OWNER", "NO_OBJECT", "MOVED_FILE"})
    void retainedInputsStillRejectUnknownAndCrossProjectOwnership(String change) {
        try (var f = new Fixture()) {
            long project = change.equals("BORROW_PROJECT") ? 8 : 7;
            long object = change.equals("NO_OBJECT") ? 999 : 11;
            switch (change) {
                case "FOREIGN_TASK" -> f.sql.update("INSERT INTO data_object_migration_tasks VALUES (18,8,99,11)");
                case "FOREIGN_HISTORY" -> {
                    f.sql.update("INSERT INTO data_file_resources VALUES (99,8,?,1,NULL)", CHECKSUM);
                    f.sql.update("INSERT INTO data_file_object_versions VALUES (18,99,11)");
                }
                case "NO_OWNER" -> f.sql.update("DELETE FROM data_object_migration_tasks");
                case "FOREIGN_SOURCE" -> f.sql.update("UPDATE data_file_source_bindings SET project_id=8 WHERE id=13");
                case "MOVED_FILE" -> f.sql.update("UPDATE data_file_resources SET project_id=8 WHERE id=9");
                default -> { }
            }
            assertThatThrownBy(() -> f.create(f.request(project, 1, "f".repeat(64), 3,
                List.of(new RetainedRef(object, "NAS_COPY_SOURCE_PROOF_REQUIRED")))))
                .isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class).hasNoCause();
            assertThat(f.count("data_nas_copy_cleanup_plans")).isZero();
            assertThat(f.count("data_nas_copy_cleanup_items")).isZero();
        }
    }

    @Test
    void retainedReplayReusesItsFrozenManifestButRejectsActualRawTupleDrift() {
        try (var f = new Fixture()) {
            f.sql.update("UPDATE data_storage_objects SET object_version=NULL WHERE id=11");
            var request = f.request(7, 1, "f".repeat(64), 1, List.of(new RetainedRef(11, "NAS_COPY_EXACT_VERSION_REQUIRED")));
            var first = f.create(request);
            var frozen = f.sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_items");
            f.clock.value = NOW.plusSeconds(1);
            var replay = f.create(request);
            assertThat(replay.planHandle()).isEqualTo(first.planHandle());
            assertThat(replay.manifestDigest()).isEqualTo(first.manifestDigest());
            assertThat(replay.expiresAt()).isEqualTo(first.expiresAt());
            assertThat(f.sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_items")).isEqualTo(frozen);
            assertThat(f.count("owned_audit")).isEqualTo(1);
            f.sql.update("UPDATE data_storage_objects SET object_version='new-exact-version' WHERE id=11");
            assertThatThrownBy(() -> f.create(request)).hasFieldOrPropertyWithValue("code", "NAS_COPY_IDEMPOTENCY_CONFLICT");
        }
    }

    @Test
    void sourceAmbiguityStaysNullableRatherThanChoosingAnActiveOrHistoricalBinding() {
        try (var f = new Fixture()) {
            f.sql.update("INSERT INTO data_file_source_bindings SELECT 14,file_id,project_id,row_version,size_bytes,source_mtime_millis,checksum,source_path_digest,source_locator,source_provider,'SOURCE_RETIRED',authority_mode,1,14 FROM data_file_source_bindings WHERE id=13");
            f.create(f.request(7, 1, "f".repeat(64), 1, List.of(new RetainedRef(11, "NAS_COPY_SOURCE_PROOF_REQUIRED"))));
            assertThat(f.sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_items"))
                .containsEntry("source_binding_id", null).containsEntry("source_row_version", null)
                .containsEntry("source_observed_at", null).containsEntry("status", "RETAINED");
        }
    }

    @Test
    void multipleAuthoritativeFilesInOneProjectAreRetainedWithoutPickingAFileOrSource() {
        try (var f = new Fixture()) {
            var history = f.candidate(7, 98, 112, 110, "history.txt");
            f.sql.update("UPDATE data_file_resources SET deleted=1 WHERE id=98");
            f.sql.update("INSERT INTO data_file_object_versions VALUES (19,?,11)", history.fileId());
            f.create(f.request(7, 1, "f".repeat(64), 1, List.of(new RetainedRef(11, "NAS_COPY_SOURCE_PROOF_REQUIRED"))));
            assertThat(f.sql.queryForMap("SELECT * FROM data_nas_copy_cleanup_items"))
                .containsEntry("file_id", null).containsEntry("source_binding_id", null).containsEntry("status", "RETAINED");
        }
    }

    @Test
    void anExistingFencedItemAlsoReturnsStableConflictInsteadOfAddingAnotherPlan() {
        try (var f = new Fixture()) {
            f.create(f.request());
            String owner = f.sql.queryForObject("SELECT item_handle FROM data_nas_copy_cleanup_items", String.class);
            f.sql.update("UPDATE data_nas_copy_key_fences SET state='FENCED',owner_item_handle=?", owner);
            assertThatThrownBy(() -> f.create(f.request(7, 1, "d".repeat(64), 1,
                List.of(new RetainedRef(11, "NAS_COPY_SOURCE_PROOF_REQUIRED")))))
                .hasFieldOrPropertyWithValue("code", "NAS_COPY_IDEMPOTENCY_CONFLICT");
            assertThat(f.count("data_nas_copy_cleanup_plans")).isEqualTo(1);
        }
    }

    @Test
    void retainedServerSnapshotDriftDuringAuditRollsBackAllPersistence() {
        try (var f = new Fixture()) {
            var request = f.request(7, 1, "f".repeat(64), 1, List.of(new RetainedRef(11, "NAS_COPY_SOURCE_PROOF_REQUIRED")));
            assertThatThrownBy(() -> f.transaction.execute(status -> f.writer.create(request, receipt -> {
                f.sql.update("INSERT INTO owned_audit VALUES (?)", receipt.planHandle());
                f.sql.update("UPDATE data_storage_objects SET object_version=NULL WHERE id=11");
            }))).hasFieldOrPropertyWithValue("code", "NAS_COPY_PLAN_SNAPSHOT_CHANGED");
            assertThat(f.count("data_nas_copy_cleanup_plans")).isZero();
            assertThat(f.count("data_nas_copy_cleanup_items")).isZero();
            assertThat(f.count("owned_audit")).isZero();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"STALE", "FUTURE", "AFTER_AUDIT", "SQL_PROOF_REJECTED", "UNKNOWN_REASON", "FENCED"})
    void unknownOrExpiredEvidenceNeverCreatesAPlan(String change) {
        try (var f = new Fixture()) {
            Snapshot item = f.item();
            switch (change) {
                case "STALE" -> f.clock.value = NOW.plusSeconds(301);
                case "FUTURE" -> f.clock.value = NOW.minusSeconds(2);
                case "SQL_PROOF_REJECTED" -> org.mockito.Mockito.doThrow(new IllegalStateException("private-bucket/目录/中文.txt"))
                    .when(f.proof).requireDatabaseSnapshotCurrent();
                case "UNKNOWN_REASON" -> item = copy(item, item.target(), NasCopyCleanupPolicy.ItemState.RETAINED,
                    "private-bucket/目录/中文.txt", null, "e".repeat(64));
                case "FENCED" -> f.sql.update("INSERT INTO data_nas_copy_key_fences VALUES (?,'MINIO','private-bucket','目录/中文.txt','FENCED',?)",
                    item.target().keyDigest(), "nci_" + UUID.randomUUID());
                default -> { }
            }
            Request request = f.request(7, 1, "f".repeat(64), 3, List.of(item));
            assertThatThrownBy(() -> f.transaction.execute(status -> f.writer.create(request, receipt -> {
                f.sql.update("INSERT INTO owned_audit VALUES (?)", receipt.planHandle());
                if (change.equals("AFTER_AUDIT")) f.clock.value = NOW.plusSeconds(301);
            }))).isInstanceOf(com.zhuoyu.delivery.shared.exception.BusinessException.class).hasNoCause().hasMessageNotContaining("private-bucket");
            assertThat(f.count("data_nas_copy_cleanup_plans")).isZero();
            assertThat(f.count("data_nas_copy_cleanup_items")).isZero();
            assertThat(f.count("owned_audit")).isZero();
        }
    }

    @Test
    void privateInputsAndReceiptsDoNotExposeCoordinatesAndWriterHasNoSpringRegistration() throws Exception {
        try (var f = new Fixture()) {
            var json = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
            assertThat(json.writeValueAsString(f.request())).isEqualTo("{}");
            assertThat(json.writeValueAsString(f.item())).isEqualTo("{}");
            assertThat(f.item().toString()).doesNotContain("private-bucket", "中文", "physical-version");
            var receipt = f.create(f.request());
            assertThat(json.writeValueAsString(receipt)).doesNotContain("private-bucket", "中文", "physical-version", "sourceUri");
            assertThat(java.lang.reflect.Modifier.isPublic(JdbcNasCopyCleanupPlanWriter.class.getModifiers())).isFalse();
            assertThat(JdbcNasCopyCleanupPlanWriter.class.getAnnotations()).isEmpty();
        }
    }

    private static Snapshot copy(Snapshot value, Target target, NasCopyCleanupPolicy.ItemState state,
        String reason, VerifiedNasProof proof, String providerDigest) {
        return new Snapshot(value.fileId(), value.sourceBindingId(), value.sourceRowVersion(), value.sourceMtimeMillis(),
            value.sourceUriDigest(), value.sourcePathDigest(), value.sourceObservedAt(), target,
            value.objectCreatedAt(), value.objectUpdatedAt(), providerDigest, state, reason, proof);
    }

    private static final class Fixture implements AutoCloseable {
        final DriverManagerDataSource source = new DriverManagerDataSource("jdbc:h2:mem:plan_writer_"
            + UUID.randomUUID().toString().replace("-", "") + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        final JdbcTemplate sql = new JdbcTemplate(source);
        final NamedParameterJdbcTemplate jdbc = new NamedParameterJdbcTemplate(source);
        final TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
        final MutableClock clock = new MutableClock();
        final JdbcNasCopyCleanupPlanWriter writer = new JdbcNasCopyCleanupPlanWriter(jdbc, clock);
        final VerifiedNasProof proof = mock(VerifiedNasProof.class);

        Fixture() {
            transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            // H2 contract fixture only: not a MySQL migration, trigger or formal acceptance.
            sql.execute("CREATE TABLE core_projects(id BIGINT PRIMARY KEY,deleted INT,status VARCHAR(24))");
            sql.execute("CREATE TABLE core_users(id BIGINT PRIMARY KEY,deleted INT,status VARCHAR(24))");
            sql.execute("CREATE TABLE data_file_resources(id BIGINT PRIMARY KEY,project_id BIGINT,checksum CHAR(64),deleted INT,logical_quarantine_record_id BIGINT)");
            sql.execute("CREATE TABLE data_file_source_bindings(id BIGINT PRIMARY KEY,file_id BIGINT,project_id BIGINT,row_version BIGINT,size_bytes BIGINT,source_mtime_millis BIGINT,checksum CHAR(64),source_path_digest CHAR(64),source_locator VARCHAR(2048),source_provider VARCHAR(32),source_state VARCHAR(32),authority_mode VARCHAR(32),deleted INT,delete_token BIGINT)");
            sql.execute("CREATE TABLE data_storage_objects(id BIGINT PRIMARY KEY,provider VARCHAR(32),bucket VARCHAR(255),object_key VARCHAR(1024),object_version VARCHAR(128),etag VARCHAR(255),checksum CHAR(64),size_bytes BIGINT,source_provider VARCHAR(32),source_uri_digest CHAR(64),source_path_digest CHAR(64),storage_state VARCHAR(32),migration_status VARCHAR(32),created_at TIMESTAMP(6),updated_at TIMESTAMP(6),last_verified_at TIMESTAMP(6),deleted INT,delete_token BIGINT)");
            sql.execute("CREATE TABLE data_object_migration_tasks(id BIGINT PRIMARY KEY,project_id BIGINT,file_id BIGINT,target_object_id BIGINT)");
            sql.execute("CREATE TABLE data_file_object_versions(id BIGINT PRIMARY KEY,file_id BIGINT,storage_object_id BIGINT)");
            sql.execute("CREATE TABLE data_nas_copy_key_fences(key_digest CHAR(64) PRIMARY KEY,provider VARCHAR(32),bucket VARCHAR(255),object_key VARCHAR(1024),state VARCHAR(16),owner_item_handle CHAR(40))");
            sql.execute("CREATE TABLE data_nas_copy_cleanup_plans(plan_handle CHAR(40) PRIMARY KEY,project_id BIGINT NOT NULL,requested_by BIGINT NOT NULL,idempotency_digest CHAR(64) NOT NULL,request_digest CHAR(64) NOT NULL,manifest_digest CHAR(64) NOT NULL,cutoff_at TIMESTAMP(6) NOT NULL,expires_at TIMESTAMP(6) NOT NULL,max_delete_bytes BIGINT NOT NULL,status VARCHAR(32) DEFAULT 'DRAFT',row_version BIGINT DEFAULT 1,created_at TIMESTAMP(6),updated_at TIMESTAMP(6),CONSTRAINT uk_nas_copy_plan_request UNIQUE(project_id,requested_by,idempotency_digest),FOREIGN KEY(project_id) REFERENCES core_projects(id),FOREIGN KEY(requested_by) REFERENCES core_users(id))");
            sql.execute("CREATE TABLE data_nas_copy_cleanup_items(item_handle CHAR(40) PRIMARY KEY,plan_handle CHAR(40) NOT NULL,item_sequence INT NOT NULL,storage_object_id BIGINT NOT NULL,file_id BIGINT,source_binding_id BIGINT,source_row_version BIGINT,source_mtime_millis BIGINT,source_uri_digest VARCHAR(128),source_path_digest VARCHAR(128),source_observed_at TIMESTAMP(6),provider VARCHAR(32),bucket VARCHAR(255),object_key VARCHAR(1024),physical_version VARCHAR(255),etag VARCHAR(255),checksum CHAR(64),size_bytes BIGINT,object_created_at TIMESTAMP(6),object_updated_at TIMESTAMP(6),key_digest CHAR(64),physical_digest CHAR(64),provider_digest CHAR(64),snapshot_digest CHAR(64) NOT NULL,status VARCHAR(24) NOT NULL,reason_code VARCHAR(80),row_version BIGINT DEFAULT 1,created_at TIMESTAMP(6),updated_at TIMESTAMP(6),UNIQUE(plan_handle,item_sequence),FOREIGN KEY(plan_handle) REFERENCES data_nas_copy_cleanup_plans(plan_handle),FOREIGN KEY(storage_object_id) REFERENCES data_storage_objects(id),FOREIGN KEY(file_id) REFERENCES data_file_resources(id),FOREIGN KEY(source_binding_id) REFERENCES data_file_source_bindings(id))");
            sql.execute("ALTER TABLE data_nas_copy_cleanup_items ADD (intent_digest CHAR(64),lease_epoch BIGINT NOT NULL DEFAULT 0,lease_token_digest CHAR(64),lease_expires_at TIMESTAMP(6),delete_submitted INT NOT NULL DEFAULT 0,delete_acknowledged INT NOT NULL DEFAULT 0,absence_confirmed_at TIMESTAMP(6))");
            sql.execute("CREATE TABLE owned_audit(plan_handle CHAR(40) PRIMARY KEY)");
            sql.update("INSERT INTO core_projects VALUES (7,0,'ACTIVE'),(8,0,'ACTIVE')");
            sql.update("INSERT INTO core_users VALUES (1,0,'ACTIVE'),(2,0,'ACTIVE')");
            sql.update("INSERT INTO data_file_resources VALUES (9,7,?,0,NULL)", CHECKSUM);
            sql.update("INSERT INTO data_file_source_bindings VALUES (13,9,7,2,3,1000,?,?,?,'NAS','SOURCE_ACTIVE','NAS_SOURCE',0,0)",
                CHECKSUM, "c".repeat(64), "/synthetic/other.txt");
            sql.update("INSERT INTO data_storage_objects VALUES (11,'MINIO','private-bucket','目录/中文.txt','physical-version','etag-one',?,3,'NAS',?,?,'OBJECT_STORED','COMPLETED',?,?,?,0,0)",
                CHECKSUM, "b".repeat(64), "c".repeat(64), Timestamp.from(OLD), Timestamp.from(OLD), Timestamp.from(OLD));
            sql.update("INSERT INTO data_object_migration_tasks VALUES (17,7,9,11)");
            when(proof.sourceBindingId()).thenReturn(13L);
            when(proof.sourceRowVersion()).thenReturn(2L);
            when(proof.sourceMtimeMillis()).thenReturn(1000L);
            when(proof.sizeBytes()).thenReturn(3L);
            when(proof.checksum()).thenReturn(CHECKSUM);
            when(proof.observedAt()).thenReturn(NOW.minusSeconds(1));
            when(proof.sourceLocatorDigest()).thenReturn(JdbcNasCopyCleanupPlanWriterTest.digest("/synthetic/other.txt"));
        }

        Snapshot item() {
            return new Snapshot(9, 13, 2, 1000, proof.sourceLocatorDigest(), "c".repeat(64), proof.observedAt(),
                new Target(11, "MINIO", "private-bucket", "目录/中文.txt", "physical-version", "etag-one", CHECKSUM, 3),
                OLD, OLD, "e".repeat(64), NasCopyCleanupPolicy.ItemState.READY, null, proof);
        }

        Request request() {
            return request(7, 1, "f".repeat(64), 3, List.of(item()));
        }

        Request request(long project, long creator, String idempotency, long maxBytes, List<? extends ItemInput> items) {
            return new Request(project, creator, idempotency, JdbcNasCopyCleanupPlanWriter.requestDigest(project, creator,
                CUTOFF, maxBytes, items.stream().map(ItemInput::storageObjectId).toList()), CUTOFF, maxBytes, items);
        }

        JdbcNasCopyCleanupPlanWriter.Created create(Request request) {
            return transaction.execute(status -> writer.create(request, receipt -> sql.update("INSERT INTO owned_audit VALUES (?)", receipt.planHandle())));
        }

        long count(String table) { return sql.queryForObject("SELECT COUNT(*) FROM " + table, Long.class); }

        Snapshot candidate(long project, long file, long binding, long object, String key) {
            sql.update("INSERT INTO data_file_resources VALUES (?,?,?,0,NULL)", file, project, CHECKSUM);
            sql.update("INSERT INTO data_file_source_bindings VALUES (?,?,?,2,3,1000,?,?,?,'NAS','SOURCE_ACTIVE','NAS_SOURCE',0,0)",
                binding, file, project, CHECKSUM, "c".repeat(64), "/synthetic/other.txt");
            sql.update("INSERT INTO data_storage_objects VALUES (?,'MINIO','private-bucket',?,'physical-version','etag-one',?,3,'NAS',?,?,'OBJECT_STORED','COMPLETED',?,?,?,0,0)",
                object, key, CHECKSUM, "b".repeat(64), "c".repeat(64), Timestamp.from(OLD), Timestamp.from(OLD), Timestamp.from(OLD));
            sql.update("INSERT INTO data_object_migration_tasks VALUES (?,?,?,?)", object + 10000, project, file, object);
            var evidence = mock(VerifiedNasProof.class);
            when(evidence.sourceBindingId()).thenReturn(binding);
            when(evidence.sourceRowVersion()).thenReturn(2L);
            when(evidence.sourceMtimeMillis()).thenReturn(1000L);
            when(evidence.sizeBytes()).thenReturn(3L);
            when(evidence.checksum()).thenReturn(CHECKSUM);
            when(evidence.observedAt()).thenReturn(NOW.minusSeconds(1));
            when(evidence.sourceLocatorDigest()).thenReturn(digest("/synthetic/other.txt"));
            return new Snapshot(file, binding, 2, 1000, evidence.sourceLocatorDigest(), "c".repeat(64), evidence.observedAt(),
                new Target(object, "MINIO", "private-bucket", key, "physical-version", "etag-one", CHECKSUM, 3),
                OLD, OLD, "e".repeat(64), NasCopyCleanupPolicy.ItemState.READY, null, evidence);
        }

        @Override public void close() { sql.execute("DROP ALL OBJECTS"); sql.execute("SHUTDOWN"); }
    }

    private static final class MutableClock extends Clock {
        volatile Instant value = NOW;
        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return value; }
    }

    private static String digest(String text) {
        try { return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
            .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8))); }
        catch (Exception unavailable) { throw new AssertionError(unavailable); }
    }
}
