package com.zhuoyu.delivery.datasteward.nas.initialization;

import java.util.Set;

final class NasIntakeFailurePolicy {
    private NasIntakeFailurePolicy() {}
    static Decision decide(String code,int failures) {
        if(code==null) code="NAS_INTAKE_PROCESSING_FAILED";
        if(Set.of("STORAGE_CONTENT_SCANNER_UNQUALIFIED","STORAGE_CONTENT_SCANNER_UNAVAILABLE",
            "STORAGE_CONTENT_VERIFICATION_UNAVAILABLE","NAS_INTAKE_SCANNER_UNAVAILABLE").contains(code))
            return new Decision(true,"REGISTERED",false,0);
        if("STORAGE_CONTENT_SAFETY_REJECTED".equals(code)) return new Decision(false,"SECURITY_BLOCKED",false,0);
        if("STORAGE_CONTENT_SCAN_ENCRYPTED".equals(code)) return new Decision(false,"FAILED",false,0);
        if("NAS_INTAKE_SOURCE_CONTINUOUSLY_CHANGING".equals(code)) return new Decision(false,"FAILED",false,0);
        if("NAS_INTAKE_LARGE_FILE_BUSY".equals(code)) return new Decision(false,"WAITING",false,30);
        if(Set.of("STORAGE_CONTENT_SOURCE_CHANGED","STORAGE_CONTENT_SOURCE_NOT_READY","STORAGE_SOURCE_NOT_STABLE",
            "STORAGE_CONTENT_SCAN_COVERAGE_EXCEEDED").contains(code)) return new Decision(false,"WAITING",false,300);
        return new Decision(false,failures>=2?"FAILED":"WAITING",true,30L*(failures+1));
    }
    record Decision(boolean projectBlocked,String state,boolean consumeFailure,long delaySeconds) {}
}
