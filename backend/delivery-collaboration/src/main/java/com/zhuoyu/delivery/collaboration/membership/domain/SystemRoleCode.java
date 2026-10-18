package com.zhuoyu.delivery.collaboration.membership.domain;

public enum SystemRoleCode {
    PROJECT_OWNER("PROJECT_OWNER", "项目负责人"),
    DISCIPLINE_LEAD("DISCIPLINE_LEAD", "专业负责人"),
    PARTICIPANT("PARTICIPANT", "项目参与人"),
    REVIEWER("REVIEWER", "审核人"),
    DOCUMENT_CONTROLLER("DOCUMENT_CONTROLLER", "资料员"),
    BIM_LEAD("BIM_LEAD", "BIM 负责人"),
    EXTERNAL_PARTICIPANT("EXTERNAL_PARTICIPANT", "受邀外部方"),
    OBSERVER("OBSERVER", "只读观察者");

    private final String code;
    private final String displayName;

    SystemRoleCode(String code, String displayName) {
        this.code = code;
        this.displayName = displayName;
    }

    public String code() {
        return code;
    }

    public String displayName() {
        return displayName;
    }
}
