package com.zhuoyu.delivery.datasteward.asset.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FileDisciplineClassifierTest {

    @Test
    void infersCommonChineseAndEnglishEngineeringDisciplines() {
        assertEquals(
            "STRUCTURE",
            FileDisciplineClassifier.inferFromText(
                "2020-440300-73-01-014785_深圳中能高重复频率X射线自由电子激光项目_高频束流测试大厅_S(6).ifc"
            ).orElseThrow()
        );
        assertEquals(
            "GENERAL",
            FileDisciplineClassifier.inferFromText(
                "深圳中能高重复频率X射线自由电子激光项目高频束流测试大厅-24-25轴模型(1).ifc"
            ).orElseThrow()
        );
        assertEquals("ARCHITECTURE", FileDisciplineClassifier.inferFromText("A栋建筑模型_ARCH.ifc").orElseThrow());
        assertEquals("HVAC", FileDisciplineClassifier.inferFromText("B1_暖通通风.ifc").orElseThrow());
        assertEquals("PLUMBING", FileDisciplineClassifier.inferFromText("1F-给排水模型.ifc").orElseThrow());
        assertEquals("ELECTRICAL", FileDisciplineClassifier.inferFromText("F2_电气_强电.ifc").orElseThrow());
        assertEquals("FIRE_PROTECTION", FileDisciplineClassifier.inferFromText("屋面消防喷淋.ifc").orElseThrow());
        assertEquals("INTELLIGENT", FileDisciplineClassifier.inferFromText("BMS智能化楼控.ifc").orElseThrow());
        assertTrue(FileDisciplineClassifier.inferFromText("test-model-001.ifc").isEmpty());
    }

    @Test
    void respectsPrecedenceExplicitThenDirDefaultThenDirNameThenFileName() {
        assertEquals(
            "HVAC",
            FileDisciplineClassifier.resolve("HVAC", "STRUCTURE", "建筑模型", "test_S.ifc").orElseThrow()
        );
        assertEquals(
            "STRUCTURE",
            FileDisciplineClassifier.resolve(null, "STRUCTURE", "建筑模型", "test_A.ifc").orElseThrow()
        );
        assertEquals(
            "PLUMBING",
            FileDisciplineClassifier.resolve(null, null, "03-给排水", "model_01.ifc").orElseThrow()
        );
        assertEquals(
            "ELECTRICAL",
            FileDisciplineClassifier.resolve(null, null, "项目文件", "hall_E.ifc").orElseThrow()
        );
    }

    @Test
    void infersStoreyLabelWhenPresent() {
        assertEquals("1F", FileDisciplineClassifier.inferStoreyLabel("高频大厅-1F-结构.ifc").orElseThrow());
        assertEquals("B2", FileDisciplineClassifier.inferStoreyLabel("B2_MEP_综合.ifc").orElseThrow());
        assertEquals("F03".replace("0", ""), FileDisciplineClassifier.inferStoreyLabel("F3-建筑.ifc").orElseThrow());
        assertTrue(FileDisciplineClassifier.inferStoreyLabel("高频束流测试大厅_S(6).ifc").isEmpty());
    }
}
