package com.zhuoyu.delivery.visualization.bimlw.domain;

import com.zhuoyu.delivery.shared.contract.bimlw.BimProfile;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class ArtifactSetPolicy {

    private static final Map<BimProfile, Set<BimOutputSlot>> REQUIRED_SLOTS = requiredSlots();

    private ArtifactSetPolicy() {
    }

    public static void requireReady(BimProfile profile, List<BimOutputSlot> slots) {
        Objects.requireNonNull(profile, "profile");
        EnumSet<BimOutputSlot> unique = uniqueSlots(slots);
        requireSlots(profile.toString(), unique, REQUIRED_SLOTS.get(profile));
    }

    public static void requireRevitBridgeOutputs(List<BimOutputSlot> slots) {
        EnumSet<BimOutputSlot> unique = uniqueSlots(slots);
        EnumSet<BimOutputSlot> required = EnumSet.of(
            BimOutputSlot.STANDARD_IFC,
            BimOutputSlot.REVIT_COMPONENT_MAPPING,
            BimOutputSlot.SECURITY_LOG
        );
        requireSlots(
            "REVIT_BRIDGE",
            unique,
            required
        );
    }

    private static EnumSet<BimOutputSlot> uniqueSlots(List<BimOutputSlot> slots) {
        Objects.requireNonNull(slots, "slots");
        EnumSet<BimOutputSlot> unique = EnumSet.noneOf(BimOutputSlot.class);
        for (BimOutputSlot slot : slots) {
            if (slot == null) {
                throw new IllegalArgumentException("output slot must not be null");
            }
            if (!unique.add(slot)) {
                throw new IllegalArgumentException("duplicate output slot: " + slot);
            }
        }
        return unique;
    }

    private static void requireSlots(
        String capability,
        Set<BimOutputSlot> actual,
        Set<BimOutputSlot> required
    ) {
        EnumSet<BimOutputSlot> missing = EnumSet.copyOf(required);
        missing.removeAll(actual);
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException(
                capability + " output set is missing required slots: " + missing
            );
        }
        EnumSet<BimOutputSlot> unexpected = EnumSet.noneOf(BimOutputSlot.class);
        unexpected.addAll(actual);
        unexpected.removeAll(required);
        if (!unexpected.isEmpty()) {
            throw new IllegalArgumentException(
                capability + " output set contains unexpected slots: " + unexpected
            );
        }
    }

    private static Map<BimProfile, Set<BimOutputSlot>> requiredSlots() {
        EnumMap<BimProfile, Set<BimOutputSlot>> required = new EnumMap<>(BimProfile.class);
        required.put(BimProfile.THUMBNAIL, EnumSet.of(
            BimOutputSlot.THUMBNAIL_IMAGE
        ));
        required.put(BimProfile.QUICK_3D, EnumSet.of(
            BimOutputSlot.QUICK_3D_MODEL
        ));
        required.put(BimProfile.BIM_VIEW, EnumSet.of(
            BimOutputSlot.THUMBNAIL_IMAGE,
            BimOutputSlot.PREVIEW_IMAGE,
            BimOutputSlot.FRAGMENTS_MODEL,
            BimOutputSlot.PROPERTIES,
            BimOutputSlot.RELATIONS,
            BimOutputSlot.COMPONENT_INDEX,
            BimOutputSlot.MODEL_METADATA,
            BimOutputSlot.QUALITY_REPORT
        ));
        required.put(BimProfile.LEGACY_BIM, EnumSet.of(
            BimOutputSlot.LEGACY_MODEL
        ));
        return Map.copyOf(required);
    }
}
