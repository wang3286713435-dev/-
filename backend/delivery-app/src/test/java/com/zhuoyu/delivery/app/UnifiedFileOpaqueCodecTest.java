package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.integration.collaboration.UnifiedFileOpaqueCodec;
import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import org.junit.jupiter.api.Test;

class UnifiedFileOpaqueCodecTest {

    private final UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();

    @Test
    void typedHandlesKeepLegacyAndCanonicalIdentitiesDistinct() {
        String legacy = codec.directoryHandle(
            "0123456789abcdef0123456789abcdef",
            42L,
            FileDirectoryIdentityMode.LEGACY_HYBRID
        );
        String canonical = codec.directoryHandle(
            "0123456789abcdef0123456789abcdef",
            42L,
            FileDirectoryIdentityMode.CANONICAL
        );

        assertThat(legacy).startsWith("ldh_").hasSize(68);
        assertThat(canonical).startsWith("cdh_").hasSize(68);
        assertThat(legacy.substring(4)).isEqualTo(canonical.substring(4));
        assertThat(codec.directoryDigest(legacy, FileDirectoryIdentityMode.LEGACY_HYBRID))
            .isEqualTo(legacy.substring(4));
        assertThatThrownBy(() ->
            codec.directoryDigest(legacy, FileDirectoryIdentityMode.CANONICAL)
        ).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void legacyPathDirectoryHandleIsOpaqueStableAndSeparateFromStoredDirectoryIds() {
        String namespace = "0123456789abcdef0123456789abcdef";
        String first = codec.legacyPathDirectoryHandle(namespace, "01_文件收发/图纸");
        String second = codec.legacyPathDirectoryHandle(namespace, "01_文件收发/图纸");
        String stored = codec.directoryHandle(
            namespace,
            73L,
            FileDirectoryIdentityMode.LEGACY_HYBRID
        );

        assertThat(first).startsWith("ldh_").isEqualTo(second).isNotEqualTo(stored);
        assertThat(codec.directoryDigest(first, FileDirectoryIdentityMode.LEGACY_HYBRID))
            .hasSize(64);
    }

    @Test
    void fileHandlesPreserveStableAssetUuidWithoutAcceptingWrongTypes() {
        String uuid = "6f0d5363-5487-4dd7-bf95-6d0700d78bc4";
        String handle = codec.fileHandle(uuid, FileDirectoryIdentityMode.LEGACY_HYBRID);

        assertThat(handle).isEqualTo("lfh_" + uuid);
        assertThat(codec.assetUuid(handle, FileDirectoryIdentityMode.LEGACY_HYBRID))
            .isEqualTo(uuid);
        assertThatThrownBy(() ->
            codec.assetUuid("ldh_" + "a".repeat(64), FileDirectoryIdentityMode.LEGACY_HYBRID)
        ).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void revisionHandlesExposeOnlyTypedDigestForServerSideLookup() {
        String handle = codec.revisionHandle(
            "0123456789abcdef0123456789abcdef",
            73L,
            FileDirectoryIdentityMode.LEGACY_HYBRID
        );

        assertThat(handle).startsWith("lrh_").hasSize(68);
        assertThat(codec.revisionDigest(handle, FileDirectoryIdentityMode.LEGACY_HYBRID))
            .isEqualTo(handle.substring(4));
        assertThatThrownBy(() ->
            codec.revisionDigest(handle, FileDirectoryIdentityMode.CANONICAL)
        ).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void bimModelHandlesMatchTheSharedViewerCanonicalReferences() {
        String model = codec.modelHandle(505L, 74L, 18497L, 73341L);
        String revision = codec.modelRevisionHandle(505L, 74L, 73341L);

        assertThat(model).isEqualTo(
            "bmm_740cc6f4760b44d1eca1ae9044c284ce40f81ddb775a249638dce78fc6f31313"
        );
        assertThat(revision).isEqualTo(
            "bmr_15cc16519355d6a8db1fdd8937b114a64e7a1063ab4424cd130355a374ca0213"
        );
        assertThatThrownBy(() -> codec.modelHandle(505L, 0L, 18497L, 73341L))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> codec.modelRevisionHandle(506L, 74L, null))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void cursorIsBoundToNamespaceAndQueryContextAndRejectsTampering() {
        String cursor = codec.cursor(
            "0123456789abcdef0123456789abcdef",
            "entries:ldh_floor:50",
            75
        );

        assertThat(cursor).startsWith("ufc_");
        assertThat(codec.cursorOffset(
            "0123456789abcdef0123456789abcdef",
            "entries:ldh_floor:50",
            cursor
        )).isEqualTo(75);
        assertThatThrownBy(() ->
            codec.cursorOffset(
                "0123456789abcdef0123456789abcdef",
                "entries:ldh_other:50",
                cursor
            )
        ).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() ->
            codec.cursorOffset(
                "0123456789abcdef0123456789abcdef",
                "entries:ldh_floor:50",
                cursor.substring(0, cursor.length() - 1) + "x"
            )
        ).isInstanceOf(IllegalArgumentException.class);
    }
}
