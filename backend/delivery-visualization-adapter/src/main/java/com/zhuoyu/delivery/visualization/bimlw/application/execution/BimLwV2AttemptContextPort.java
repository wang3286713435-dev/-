package com.zhuoyu.delivery.visualization.bimlw.application.execution;

import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptClaim;
import com.zhuoyu.delivery.visualization.bimlw.persistence.context.BimLwV2AttemptContext;

/** Read-only, fenced context boundary for an already-owned attempt. */
public interface BimLwV2AttemptContextPort {

    BimLwV2AttemptContext loadForExecution(BimLwV2AttemptClaim claim);

    void assertStillOwned(BimLwV2AttemptClaim claim);
}
