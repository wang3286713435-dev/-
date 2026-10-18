package com.zhuoyu.delivery.visualization.bimlw.transfer.publication;

@FunctionalInterface
interface PortableDockerFragmentsProbeCommandExecutor {

    void execute(PortableDockerFragmentsProbeCommand command) throws Exception;
}
