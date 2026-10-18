package com.zhuoyu.delivery.visualization.orchestration;

public class BlenderWorkerException extends RuntimeException {

    private final String code;

    public BlenderWorkerException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }

    public static BlenderWorkerException notConfigured() {
        return new BlenderWorkerException("BLENDER_NOT_CONFIGURED",
            "Blender 快速预览引擎尚未配置，平台未创建转换结果。");
    }
}
