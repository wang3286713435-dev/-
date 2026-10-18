package com.zhuoyu.delivery.visualization.bimlw.domain;

import java.util.Objects;

public record BimJobSourceBinding(
    BimJobIdentity jobIdentity,
    BimSourceObjectRef source
) {

    public BimJobSourceBinding {
        jobIdentity = Objects.requireNonNull(jobIdentity, "jobIdentity");
        source = Objects.requireNonNull(source, "source");
    }
}
