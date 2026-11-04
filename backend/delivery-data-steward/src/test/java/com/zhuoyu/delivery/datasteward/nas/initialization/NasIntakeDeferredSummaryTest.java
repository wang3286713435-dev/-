package com.zhuoyu.delivery.datasteward.nas.initialization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class NasIntakeDeferredSummaryTest {
    @Test void workerLeaseValidationNeverReadsThePresentationSummary() {
        var jdbc=mock(NamedParameterJdbcTemplate.class);
        var reader=mock(NasIntakeDeferredSummaryReader.class);
        var root=new NasInitializationRepository.Root(7,"nsp_fixture",11,"a".repeat(64),"b".repeat(64),"rules",1,0,0);
        var run=new com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun(root.handle(),"nsr_fixture",1,5,"INITIALIZE",
            com.zhuoyu.delivery.shared.contract.nas.NasInitializationStatus.RUNNING,
            com.zhuoyu.delivery.shared.contract.nas.NasInitializationPhase.OBJECTIFY,
            com.zhuoyu.delivery.shared.contract.nas.NasInitializationProgress.empty(),Instant.EPOCH,false,false);
        when(jdbc.query(anyString(),anyMap(),org.mockito.ArgumentMatchers
            .<org.springframework.jdbc.core.RowMapper<com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun>>any()))
            .thenReturn(List.of(run));
        when(jdbc.queryForList(eq("SELECT id FROM core_projects WHERE id=:project FOR UPDATE"),anyMap(),eq(Long.class)))
            .thenReturn(List.of(7L));
        when(jdbc.queryForObject(anyString(),any(org.springframework.jdbc.core.namedparam.SqlParameterSource.class),eq(Boolean.class)))
            .thenReturn(true);
        when(jdbc.queryForObject(anyString(),anyMap(),eq(Boolean.class))).thenReturn(true);
        var repository=new NasInitializationRepository(jdbc,reader);
        boolean active=org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive();
        boolean readOnly=org.springframework.transaction.support.TransactionSynchronizationManager.isCurrentTransactionReadOnly();
        try {
            org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(true);
            org.springframework.transaction.support.TransactionSynchronizationManager.setCurrentTransactionReadOnly(false);
            var result=repository.requireLease(root,new NasInitializationLease(root.handle(),run.runHandle(),1,1,5,"fixture-token"));
            assertThat(result).isEqualTo(run);
            verifyNoInteractions(reader);
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(active);
            org.springframework.transaction.support.TransactionSynchronizationManager.setCurrentTransactionReadOnly(readOnly);
        }
    }

    @Test void aNonTimeoutDatabaseReadFailureAlsoLeavesTheSummaryUnknown() {
        var jdbc=mock(NamedParameterJdbcTemplate.class);
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("isolated read failure"))
            .when(jdbc).execute(anyString(),any(org.springframework.jdbc.core.namedparam.SqlParameterSource.class),
                any(org.springframework.jdbc.core.PreparedStatementCallback.class));
        var summary=new NasIntakeDeferredSummaryReader(jdbc,34359738368L).read(List.of("run-a")).get("run-a");
        assertThat(summary.available()).isFalse();
        assertThat(summary.deferredFiles()).isNull();
        assertThat(summary.reasons()).isEmpty();
    }

    @Test void productionInjectionUsesTheConfiguredReaderWithoutAnAmbiguousConstructor() {
        try(var context=new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource(
                "isolated-capacity",java.util.Map.of(NasIntakeDeferredSummaryReader.CAPACITY_KEY,"68719476736")));
            context.registerBean(NamedParameterJdbcTemplate.class,() -> mock(NamedParameterJdbcTemplate.class));
            context.register(NasIntakeDeferredSummaryReader.class,NasInitializationRepository.class);
            context.refresh();
            var reader=context.getBean(NasIntakeDeferredSummaryReader.class);
            assertThat(reader).extracting("maxFileBytes").isEqualTo(68719476736L);
            assertThat(context.getBean(NasInitializationRepository.class)).extracting("deferred").isSameAs(reader);
        }
    }

    @Test void aPageUsesOneParameterizedDeadlineBoundedQueryAndRejectsUnboundedInput() throws Exception {
        var jdbc=mock(NamedParameterJdbcTemplate.class);
        var statement=mock(java.sql.PreparedStatement.class);
        var rs=mock(java.sql.ResultSet.class);
        when(statement.executeQuery()).thenReturn(rs);
        doAnswer(call -> {
            String sql=call.getArgument(0);
            var params=call.<org.springframework.jdbc.core.namedparam.SqlParameterSource>getArgument(1);
            assertThat(sql).contains("MAX_EXECUTION_TIME(1500)","entry.scan_epoch=inventory.scan_epoch",
                "entry.publication_state='WAITING'","inventory.run_handle IN (:handles)");
            assertThat(sql).doesNotContain("run-1");
            assertThat((List<?>)params.getValue("handles")).hasSize(50);
            return call.<org.springframework.jdbc.core.PreparedStatementCallback<?>>getArgument(2).doInPreparedStatement(statement);
        }).when(jdbc).execute(anyString(),any(org.springframework.jdbc.core.namedparam.SqlParameterSource.class),
            any(org.springframework.jdbc.core.PreparedStatementCallback.class));
        var reader=new NasIntakeDeferredSummaryReader(jdbc,34359738368L);
        var handles=java.util.stream.IntStream.rangeClosed(1,50).mapToObj(id -> "run-"+id).toList();
        assertThat(reader.read(handles)).hasSize(50).allSatisfy((handle,summary) -> {
            assertThat(summary.available()).isTrue();
            assertThat(summary.deferredFiles()).isZero();
        });
        verify(statement).setQueryTimeout(2);
        verify(statement).setMaxRows(201);
        verify(jdbc,times(1)).execute(anyString(),any(org.springframework.jdbc.core.namedparam.SqlParameterSource.class),
            any(org.springframework.jdbc.core.PreparedStatementCallback.class));
        clearInvocations(jdbc);
        assertThat(reader.read(List.of())).isEmpty();
        assertThatThrownBy(() -> reader.read(List.of("same","same"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> reader.read(java.util.stream.IntStream.rangeClosed(1,51).mapToObj(id -> "run-"+id).toList()))
            .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(jdbc);
    }

    @Test void aTimedOutSummaryIsUnknownAndNeverReportedAsZero() {
        var jdbc=mock(NamedParameterJdbcTemplate.class);
        doThrow(new org.springframework.dao.QueryTimeoutException("isolated deadline"))
            .when(jdbc).execute(anyString(),any(org.springframework.jdbc.core.namedparam.SqlParameterSource.class),
                any(org.springframework.jdbc.core.PreparedStatementCallback.class));
        var summary=new NasIntakeDeferredSummaryReader(jdbc,34359738368L).read(List.of("run-a")).get("run-a");
        assertThat(summary.available()).isFalse();
        assertThat(summary.deferredFiles()).isNull();
        assertThat(summary.reasons()).isEmpty();
        assertThat(summary.nextRetryAt()).isNull();
        assertThat(summary.capacity()).isNull();
    }

    @Test void onlyCurrentEpochEligibleWaitingFilesContributeToTheBoundedSummary() {
        var jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:deferred-" + UUID.randomUUID()
            + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
        jdbc.execute("CREATE TABLE data_nas_intake_inventory(run_handle VARCHAR(80),scan_epoch BIGINT)");
        jdbc.execute("""
            CREATE TABLE data_nas_intake_entries(run_handle VARCHAR(80),scan_epoch BIGINT,publication_state VARCHAR(24),
              entry_kind VARCHAR(24),exclusion_reason VARCHAR(80),failure_code VARCHAR(80),size_bytes BIGINT,retry_after TIMESTAMP(6))
            """);
        jdbc.update("INSERT INTO data_nas_intake_inventory VALUES('run-a',2),('run-b',1)");
        jdbc.update("""
            INSERT INTO data_nas_intake_entries VALUES
              ('run-a',2,'WAITING','FILE',NULL,'STORAGE_CONTENT_SCAN_COVERAGE_EXCEEDED',40000000000,'2026-11-04 12:05:00'),
              ('run-a',2,'WAITING','FILE',NULL,'NAS_INTAKE_LARGE_FILE_BUSY',200000000,'2026-11-04 12:00:30'),
              ('run-a',1,'WAITING','FILE',NULL,'STORAGE_CONTENT_SCAN_COVERAGE_EXCEEDED',50000000000,'2026-11-04 11:00:00'),
              ('run-a',2,'VERIFIED','FILE',NULL,NULL,1,NULL),
              ('run-a',2,'WAITING','FILE','SYSTEM_FILE','NAS_INTAKE_LARGE_FILE_BUSY',1,NULL),
              ('run-a',2,'WAITING','DIRECTORY',NULL,'NAS_INTAKE_LARGE_FILE_BUSY',0,NULL),
              ('run-b',1,'WAITING','FILE',NULL,'NAS_INTAKE_LARGE_FILE_BUSY',1,NULL)
            """);
        // Bind instants through JDBC, rather than interpreting a timezone-free SQL literal as UTC.
        jdbc.update("UPDATE data_nas_intake_entries SET retry_after=? WHERE run_handle='run-a' AND scan_epoch=2 AND failure_code='NAS_INTAKE_LARGE_FILE_BUSY'",
            java.sql.Timestamp.from(Instant.parse("2026-11-04T12:00:30Z")));
        jdbc.update("UPDATE data_nas_intake_entries SET retry_after=? WHERE run_handle='run-a' AND scan_epoch=2 AND failure_code='STORAGE_CONTENT_SCAN_COVERAGE_EXCEEDED'",
            java.sql.Timestamp.from(Instant.parse("2026-11-04T12:05:00Z")));

        var summaries = new NasIntakeDeferredSummaryReader(new NamedParameterJdbcTemplate(jdbc),34359738368L)
            .read(List.of("run-a"));
        assertThat(summaries).containsOnlyKeys("run-a");
        var summary = summaries.get("run-a");
        assertThat(summary.available()).isTrue();
        assertThat(summary.deferredFiles()).isEqualTo(2);
        assertThat(summary.nextRetryAt()).isEqualTo(Instant.parse("2026-11-04T12:00:30Z"));
        assertThat(summary.reasons()).extracting(reason -> reason.reasonCode())
            .containsExactly("CAPACITY_LIMIT","LARGE_FILE_BUSY");
        assertThat(summary.capacity().maxFileBytes()).isEqualTo(34359738368L);
        assertThat(summary.capacity().largestDeferredFileBytes()).isEqualTo(40000000000L);
    }
}
