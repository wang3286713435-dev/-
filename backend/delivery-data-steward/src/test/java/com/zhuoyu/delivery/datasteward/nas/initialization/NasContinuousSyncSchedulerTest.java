package com.zhuoyu.delivery.datasteward.nas.initialization;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import java.util.List;
import org.junit.jupiter.api.Test;
class NasContinuousSyncSchedulerTest {
    @Test void admissionIsBoundedAndOneRevokedActorDoesNotStopOtherProjects() {
        var repository=mock(NasInitializationRepository.class);var init=mock(NasInitializationApplicationService.class);
        var first=new NasInitializationRepository.SyncCandidate("nsp_first",1,"nsr_previous",7);
        var second=new NasInitializationRepository.SyncCandidate("nsp_second",2,"nsr_previous2",8);
        when(repository.dueCompleted(300,2)).thenReturn(List.of(first,second));
        when(init.synchronizeCompleted(first)).thenThrow(NasInitializationRepository.conflict("CORE_SYSTEM_ROLE_MANAGE_FORBIDDEN"));
        var gate=new FileWorkGate(FileWorkGate.Mode.OPEN);
        new NasContinuousSyncScheduler(repository,init,gate,300).tick();
        verify(init).synchronizeCompleted(first);verify(init).synchronizeCompleted(second);
        assertThat(gate.snapshot().activeWork()).isZero();
    }
    @Test void maintenanceAndOwnershipLossCannotScheduleNewWork() {
        var repository=mock(NasInitializationRepository.class);var init=mock(NasInitializationApplicationService.class);
        new NasContinuousSyncScheduler(repository,init,new FileWorkGate(FileWorkGate.Mode.QUIESCENT),300).tick();
        verifyNoInteractions(repository,init);
        var owned=new java.util.concurrent.atomic.AtomicBoolean(true);
        var gate=new FileWorkGate(FileWorkGate.Mode.OPEN,1,s->{},()->{if(!owned.get())throw new IllegalStateException("lost");});
        when(repository.dueCompleted(300,2)).thenAnswer(call->{owned.set(false);return List.of(
            new NasInitializationRepository.SyncCandidate("nsp_first",1,"nsr_previous",7));});
        new NasContinuousSyncScheduler(repository,init,gate,300).tick();
        verifyNoInteractions(init);
        assertThat(gate.snapshot().activeWork()).isZero();
    }
    @Test void excessivePollRateIsRejected() {
        assertThatIllegalArgumentException().isThrownBy(()->new NasContinuousSyncScheduler(null,null,null,0));
    }
}
