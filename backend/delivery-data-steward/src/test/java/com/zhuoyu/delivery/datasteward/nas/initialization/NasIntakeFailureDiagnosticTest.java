package com.zhuoyu.delivery.datasteward.nas.initialization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;

class NasIntakeFailureDiagnosticTest {
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void processorKeepsDirectBusinessCodeButDoesNotReclassifyWrappedFailure(boolean wrapped) {
        var initialization=mock(NasInitializationApplicationService.class);
        var runs=mock(NasInitializationRepository.class);
        var inventory=mock(NasIntakeInventoryRepository.class);
        var root=mock(NasInitializationRepository.Root.class);
        var run=mock(com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun.class);
        var lease=new NasInitializationLease("project","run",1,1,0,"private-token");
        var business=new com.zhuoyu.delivery.shared.exception.BusinessException(
            "EXISTING_BUSINESS_CODE","secret",org.springframework.http.HttpStatus.CONFLICT);
        RuntimeException failure=wrapped?new IllegalStateException("secret",business):business;
        when(runs.claimable()).thenReturn(java.util.List.of(new NasInitializationRepository.Claimable("project","run",1,0)));
        when(initialization.claim(1,"project","run",0,"worker",120)).thenReturn(lease);
        when(initialization.withLease(any(),any())).thenThrow(failure).thenAnswer(call->{
            java.util.function.BiFunction<NasInitializationRepository.Root,
                com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun,Object> operation=call.getArgument(1);
            return operation.apply(root,run);
        });
        var gate=new com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate(
            com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate.Mode.OPEN);
        var processor=new NasProjectIntakeProcessor(initialization,runs,inventory,null,null,null,null,null,null,null,
            null,java.nio.file.Path.of("/unused"),1,gate);
        assertThat(processor.runOne("worker")).isTrue();
        verify(inventory).failure("run",wrapped?"NAS_INTAKE_PROCESSING_FAILED":"EXISTING_BUSINESS_CODE",false);
        verify(runs).fail(lease);verify(runs,never()).delay(any(),anyInt());verify(runs,never()).yield(any());
        assertThat(gate.snapshot().activeWork()).isZero();
    }

    @Test void extractsNestedSqlMetadataWithoutChangingExceptionClassification() {
        var sql=new SQLException("password=secret /Volumes/private SQL INSERT values", "HY000",1419);
        var failure=new IllegalStateException("jdbc:mysql://secret",new RuntimeException("private path",sql));
        var result=NasIntakeFailureDiagnostic.summarize(failure);
        assertThat(result.exceptionClasses()).containsExactly(IllegalStateException.class.getName(),
            RuntimeException.class.getName(),SQLException.class.getName());
        assertThat(result.sql()).containsExactly(new NasIntakeFailureDiagnostic.SqlEvidence(2,"HY000",1419));
        assertThat(result.cycle()).isFalse();assertThat(result.truncated()).isFalse();
        assertThat(result.toString()).doesNotContain("password","secret","Volumes","INSERT","jdbc:");
        assertThat(failure.getCause().getCause()).isSameAs(sql);
    }

    @Test void cyclicCausesTerminateByIdentity() {
        var first=new RuntimeException("first-secret");var second=new RuntimeException("second-secret");
        first.initCause(second);second.initCause(first);
        var result=NasIntakeFailureDiagnostic.summarize(first);
        assertThat(result.exceptionClasses()).hasSize(2);
        assertThat(result.cycle()).isTrue();assertThat(result.truncated()).isFalse();
    }

    @Test void longChainStopsAtEightAndDoesNotInspectTheSecretTail() {
        Throwable failure=new SQLException("secret tail","42000",99);
        for(int i=0;i<20;i++)failure=new RuntimeException("secret-"+i,failure);
        var result=NasIntakeFailureDiagnostic.summarize(failure);
        assertThat(result.exceptionClasses()).hasSize(NasIntakeFailureDiagnostic.MAX_CAUSES);
        assertThat(result.sql()).isEmpty();assertThat(result.truncated()).isTrue();assertThat(result.cycle()).isFalse();
        assertThat(result.toString()).hasSizeLessThan(2000).doesNotContain("secret");
    }

    @Test void sqlStateRejectsArbitraryTextAndMessagesAreNeverReadOrRendered() {
        var failure=new SQLException("do-not-render","password=secret\n/Volumes/company",123) {
            @Override public String getMessage(){throw new AssertionError("message accessed");}
            @Override public String getLocalizedMessage(){throw new AssertionError("localized message accessed");}
            @Override public String toString(){throw new AssertionError("throwable rendered");}
        };
        var result=NasIntakeFailureDiagnostic.summarize(failure);
        assertThat(result.sql()).containsExactly(new NasIntakeFailureDiagnostic.SqlEvidence(0,"INVALID",123));
        assertThat(result.toString()).doesNotContain("password","secret","Volumes","do-not-render");
    }

    @Test void nullSqlStateAndBrokenCauseAccessorRemainSafe() {
        var sql=new SQLException("secret",null,7);
        assertThat(NasIntakeFailureDiagnostic.summarize(sql).sql()).containsExactly(
            new NasIntakeFailureDiagnostic.SqlEvidence(0,"UNKNOWN",7));
        var failure=new RuntimeException("secret") {
            @Override public synchronized Throwable getCause(){throw new IllegalStateException("private secret");}
        };
        var result=NasIntakeFailureDiagnostic.summarize(failure);
        assertThat(result.inaccessible()).isTrue();assertThat(result.toString()).doesNotContain("secret");
    }
}
