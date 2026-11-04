package com.zhuoyu.delivery.datasteward.nas.initialization;

import com.zhuoyu.delivery.datasteward.maintenance.FileWorkGate;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.scheduling.annotation.Scheduled;

/** Admits bounded new RECONCILE runs; the existing intake pool owns all scanning and objectification. */
public final class NasContinuousSyncScheduler {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(NasContinuousSyncScheduler.class);
    private final NasInitializationRepository repository;
    private final NasInitializationApplicationService initialization;
    private final FileWorkGate gate;
    private final int cooldownSeconds;
    private final AtomicBoolean polling=new AtomicBoolean();
    public NasContinuousSyncScheduler(NasInitializationRepository repository,NasInitializationApplicationService initialization,
        FileWorkGate gate,int cooldownSeconds) {
        if(cooldownSeconds<60 || cooldownSeconds>86400) throw new IllegalArgumentException("Invalid synchronization interval");
        this.repository=repository;this.initialization=initialization;this.gate=gate;this.cooldownSeconds=cooldownSeconds;
    }
    @Scheduled(fixedDelayString="${delivery.nas.initialization.sync.poll-ms:30000}")
    public void tick() {
        if(!polling.compareAndSet(false,true))return;
        try(var admitted=gate.open(FileWorkGate.Kind.NAS_SCAN)) {
            for(var candidate:repository.dueCompleted(cooldownSeconds,2)) {
                try(var checked=gate.open(FileWorkGate.Kind.NAS_SCAN)) { initialization.synchronizeCompleted(candidate); }
                catch(BusinessException rejected) {
                    LOG.debug("NAS synchronization admission skipped code={}",rejected.getCode());
                }
            }
        } catch(BusinessException unavailable) {
            if(!"PLATFORM_FILE_MAINTENANCE".equals(unavailable.getCode()))throw unavailable;
        } finally { polling.set(false); }
    }
}
