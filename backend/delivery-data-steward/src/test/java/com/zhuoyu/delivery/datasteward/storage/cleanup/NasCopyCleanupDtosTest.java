package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.validation.Validation;
import java.time.Instant;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

class NasCopyCleanupDtosTest {
    @Test void publicItemReceiptsContainNoPhysicalOrSourceIdentityFields() throws Exception {
        var item = new NasCopyCleanupDtos.PlanItem("nci_00000000-0000-0000-0000-000000000001", 1,
            "RETAINED", "NAS_COPY_REFERENCE_PRESENT", 4L, 1);
        var json = new com.fasterxml.jackson.databind.ObjectMapper().readTree(
            new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsBytes(item));
        var names = new java.util.HashSet<String>();
        json.fieldNames().forEachRemaining(names::add);
        assertEquals(java.util.Set.of("itemHandle", "sequence", "status", "reasonCode", "sizeBytes", "rowVersion"), names);
    }
    @Test void pauseCannotSupplyAnExecutionLimitOrPhysicalTarget() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            assertTrue(factory.getValidator().validate(new NasCopyCleanupDtos.PauseRequest("a".repeat(64), 1L)).isEmpty());
            assertEquals(java.util.List.of("manifestSha256", "expectedRowVersion"),
                java.util.Arrays.stream(NasCopyCleanupDtos.PauseRequest.class.getRecordComponents())
                    .map(java.lang.reflect.RecordComponent::getName).toList());
        }
    }
    @Test void commandsRequireTheFrozenManifestVersionAndAnExplicitSmallLimit() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            assertTrue(validator.validate(new NasCopyCleanupDtos.CommandRequest("a".repeat(64), 1L, 10)).isEmpty());
            assertEquals(3, validator.validate(new NasCopyCleanupDtos.CommandRequest("not-a-digest", -1L, 11)).size());
            assertEquals(3, validator.validate(new NasCopyCleanupDtos.CommandRequest(null, null, null)).size());
        }
    }
    @Test void preparationInputHasABoundedPositiveAdministrationScope() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            var hundred = LongStream.rangeClosed(1, 100).boxed().toList();
            assertTrue(validator.validate(new NasCopyCleanupDtos.PlanRequest(505L, hundred,
                Instant.parse("2026-11-02T00:00:00Z"), 1024L)).isEmpty());
            assertEquals(1, validator.validate(new NasCopyCleanupDtos.PlanRequest(505L,
                LongStream.rangeClosed(1, 101).boxed().toList(), Instant.now(), 1024L)).size());
            assertEquals(4, validator.validate(new NasCopyCleanupDtos.PlanRequest(0L,
                java.util.List.of(0L), null, 0L)).size());
        }
    }
}
