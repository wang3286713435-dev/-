package com.zhuoyu.delivery.visualization.bimlw.runtime;

/** Supported runtime boundaries; Linux Docker is deliberately absent. */
public enum BimLwContainerRuntimeKind {
    PODMAN_ROOTLESS,
    DOCKER_DESKTOP_CANDIDATE
}
