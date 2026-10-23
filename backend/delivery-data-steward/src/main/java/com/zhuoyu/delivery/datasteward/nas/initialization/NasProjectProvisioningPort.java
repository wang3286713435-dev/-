package com.zhuoyu.delivery.datasteward.nas.initialization;

public interface NasProjectProvisioningPort {
    PreparedProject create(long actor, String trustedName, String privateSourcePath, Long ownerUserId);
    void ensureInfrastructure(long actor, long projectId);

    record PreparedProject(long projectId, long mappingId) {}
}
