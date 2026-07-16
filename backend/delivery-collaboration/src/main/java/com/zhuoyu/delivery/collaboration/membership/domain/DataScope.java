package com.zhuoyu.delivery.collaboration.membership.domain;

public enum DataScope {
    SELF,
    UNIT,
    DISCIPLINE,
    SHARED,
    PROJECT;

    public boolean covers(DataScope requested) {
        return this == PROJECT || this == requested;
    }
}
