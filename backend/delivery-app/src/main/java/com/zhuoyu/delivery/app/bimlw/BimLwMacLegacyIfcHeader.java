package com.zhuoyu.delivery.app.bimlw;

import com.zhuoyu.delivery.datasteward.fieldupload.IfcStepHeader;

final class BimLwMacLegacyIfcHeader {
    static final int LIMIT_BYTES = IfcStepHeader.LIMIT_BYTES;

    private BimLwMacLegacyIfcHeader() {}

    static boolean matches(byte[] bytes) {
        return IfcStepHeader.matches(bytes);
    }
}
