package com.zhuoyu.delivery.datasteward.nas.initialization;

import com.fasterxml.jackson.annotation.JsonIgnore;

// Internal capability, never a REST DTO or a worker command-line argument.
public record NasInitializationLease(String projectHandle, String runHandle, long actorId,
                                     long epoch, long rowVersion, @JsonIgnore String token) {
    @Override public String toString() {
        return "NasInitializationLease[run=" + runHandle + ",epoch=" + epoch + ",rowVersion=" + rowVersion + ",token=REDACTED]";
    }
}
