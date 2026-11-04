package com.zhuoyu.delivery.datasteward.nas.initialization;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.PathMappingResponse;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetPathMappingRepository;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.PinnedDirectoryPort;
import com.zhuoyu.delivery.datasteward.nas.intake.inventory.ResumableNasInventoryReader;
import com.zhuoyu.delivery.datasteward.storage.StorageMigrationApplicationService;
import com.zhuoyu.delivery.datasteward.storage.StorageService;
import com.zhuoyu.delivery.datasteward.storage.reconciliation.NasGenerationContentSafetyVerifier;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationPhase;
import com.zhuoyu.delivery.shared.contract.nas.NasInitializationRun;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;

class NasProjectIntakeSourceRefreshTest {
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "true,STORAGE_CONTENT_SOURCE_CHANGED,RESCAN",
        "true,STORAGE_CONTENT_SOURCE_NOT_READY,RESCAN",
        "true,STORAGE_SOURCE_NOT_STABLE,RESCAN",
        "false,STORAGE_CONTENT_SOURCE_CHANGED,WAIT_ENTRY",
        "true,STORAGE_CONTENT_SCANNER_UNAVAILABLE,FAIL_PROJECT",
        "true,STORAGE_CONTENT_SOURCE_CHANGED,LIMIT_EXHAUSTED"
    })
    void sourceChangesRescanOnlyWhenEnabledAndDependencyFailuresAreNotInputDrift(boolean enabled,String code,String outcome) {
        var init=mock(NasInitializationApplicationService.class);var runs=mock(NasInitializationRepository.class);
        var inventory=mock(NasIntakeInventoryRepository.class);var mappings=mock(AssetPathMappingRepository.class);
        var scanner=mock(NasProjectRootScanner.class);var safety=mock(NasGenerationContentSafetyVerifier.class);
        var objects=mock(StorageMigrationApplicationService.class);var reader=mock(ResumableNasInventoryReader.class);
        var storage=mock(StorageService.class);var publisher=mock(NasIntakeCanonicalPublisher.class);
        String runHandle="nsr_"+UUID.randomUUID(),project="nsp_"+UUID.randomUUID(),identity="a".repeat(64);
        var lease=new NasInitializationLease(project,runHandle,1,1,0,"isolated-token");
        var next=new NasInitializationLease(project,runHandle,1,1,1,"isolated-token");
        var root=mock(NasInitializationRepository.Root.class);when(root.projectId()).thenReturn(7L);when(root.mappingId()).thenReturn(9L);
        when(root.identity()).thenReturn(identity);when(root.latestGeneration()).thenReturn(1L);
        var mapping=mock(PathMappingResponse.class);when(mapping.nasPath()).thenReturn("/isolated/authority/project");
        when(mappings.requireById(9L)).thenReturn(mapping);
        var run=mock(NasInitializationRun.class);when(run.phase()).thenReturn(NasInitializationPhase.OBJECTIFY);
        when(run.progress()).thenReturn(new com.zhuoyu.delivery.shared.contract.nas.NasInitializationProgress(
            1,1,0,0,0,0,0,4,0,true,1L,4L,null));
        when(runs.checkpoint(eq(root),eq(lease),eq(NasInitializationPhase.OBJECTIFY),any(),eq(""))).thenReturn(next);
        when(runs.claimable()).thenReturn(List.of(new NasInitializationRepository.Claimable(project,runHandle,1,0)));
        when(init.claim(1,project,runHandle,0,"fixture-worker",120)).thenReturn(lease);
        when(init.withLease(any(),any())).thenAnswer(call->{
            java.util.function.BiFunction<NasInitializationRepository.Root,NasInitializationRun,Object> operation=call.getArgument(1);
            return operation.apply(root,run);
        });
        when(inventory.epoch(runHandle)).thenReturn(1L);
        var entry=new NasIntakeInventoryRepository.WorkEntry(runHandle,1,"b".repeat(64),"sample.txt","FILE",4,Instant.EPOCH,identity,11L,0);
        when(inventory.work(runHandle,"REGISTERED",1)).thenReturn(List.of(entry));
        var admitted=new PinnedDirectoryPort.AdmittedRoot(runHandle+":1:1",Path.of("/isolated/authority"),
            Path.of("/isolated/authority/project"),identity,identity,"fixture","fixture");
        when(scanner.admitWorkerRoot(any(),eq(identity),anyString())).thenReturn(admitted);
        when(safety.prepareForIntake(eq(7L),eq(11L),eq(admitted),any())).thenThrow(
            new BusinessException(code,"Isolated failure",HttpStatus.CONFLICT));
        when(inventory.restartChangedSource(root,lease,entry,admitted,reader)).thenReturn(next);
        if(outcome.equals("LIMIT_EXHAUSTED"))when(inventory.restartChangedSource(root,lease,entry,admitted,reader))
            .thenThrow(new BusinessException("NAS_INTAKE_SOURCE_CONTINUOUSLY_CHANGING","Isolated rescan limit",HttpStatus.CONFLICT));
        var gate=new FileWorkGate(FileWorkGate.Mode.OPEN);
        var processor=new NasProjectIntakeProcessor(init,runs,inventory,mappings,scanner,reader,publisher,safety,objects,storage,
            new ObjectMapper(),Path.of("/unused"),1,gate);
        processor.configureSourceRefresh(enabled);

        assertThat(processor.runOne("fixture-worker")).isTrue();

        if(outcome.equals("RESCAN") || outcome.equals("LIMIT_EXHAUSTED")) {
            verify(inventory).restartChangedSource(root,lease,entry,admitted,reader);
            if(outcome.equals("RESCAN"))verify(inventory,never()).fileFailure(any(),anyString(),any());
            else verify(inventory).fileFailure(eq(entry),eq("NAS_INTAKE_SOURCE_CONTINUOUSLY_CHANGING"),
                argThat(decision->decision.state().equals("FAILED") && !decision.consumeFailure()));
        } else {
            verify(inventory,never()).restartChangedSource(any(),any(),any(),any(),any());
            if(outcome.equals("WAIT_ENTRY"))verify(inventory).fileFailure(eq(entry),eq(code),any());
        }
        if(outcome.equals("FAIL_PROJECT")) {
            verify(inventory).failure(runHandle,code,false);verify(runs).fail(lease);verify(runs,never()).yield(any());
        } else {
            verify(inventory,never()).failure(anyString(),anyString(),anyBoolean());verify(runs).yield(next);verify(runs,never()).fail(any());
        }
        verifyNoInteractions(objects,storage,publisher);
        assertThat(gate.snapshot().activeWork()).isZero();
    }
}
