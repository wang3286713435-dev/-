package com.zhuoyu.delivery.integration.collaboration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import org.junit.jupiter.api.Test;

class UnifiedFileOpaqueCodecCompatibilityTest {

    private static final String NAMESPACE = "0123456789abcdef0123456789abcdef";

    @Test
    void legacyDirectoryBytesRemainStableWhileProjectionCursorsAreGenerationBound() {
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();

        String storedDirectory = codec.directoryHandle(
            NAMESPACE,
            12L,
            FileDirectoryIdentityMode.LEGACY_HYBRID
        );
        String legacyPathDirectory = codec.legacyPathDirectoryHandle(
            NAMESPACE,
            "design/drawings"
        );

        assertThat(storedDirectory).isEqualTo(
            "ldh_e0c40c186977cb5a446477101b8816617dfe52849545913507787ee53ab608a3"
        );
        assertThat(legacyPathDirectory).isEqualTo(
            "ldh_79f15824dbc57d9336cbe5cb345c58c4f0cc53fae421d9ccf94aa356ba31940a"
        );
        String legacyCursor = codec.cursor(
            NAMESPACE,
            "entries:" + storedDirectory + ":20",
            1
        );
        assertThat(legacyCursor).isEqualTo(
            "ufc_MS44M2Y4NGYzNTk3Zjc5ODg1ODg0OTgwNzIwY2RhNjg3YjVjODk3MGFhZTg2MmYyYmI4MzJlNmQ0NWU4YmFhNTc1"
        );
        assertThat(codec.cursorOffset(
            NAMESPACE,
            "entries:" + storedDirectory + ":20",
            legacyCursor
        )).isEqualTo(1);

        String projectedCursor = codec.cursor(
            NAMESPACE,
            "projection:7:entries:" + storedDirectory + ":20",
            1
        );
        assertThat(codec.cursorOffset(
            NAMESPACE,
            "projection:7:entries:" + storedDirectory + ":20",
            projectedCursor
        )).isEqualTo(1);
        assertThatThrownBy(() -> codec.cursorOffset(
            NAMESPACE,
            "projection:8:entries:" + storedDirectory + ":20",
            projectedCursor
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> codec.cursorOffset(
            NAMESPACE,
            "projection:7:entries:" + storedDirectory + ":20",
            legacyCursor
        )).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void projectedDirectoryDigestMustBeACompleteSha256Value() {
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();

        assertThatThrownBy(() -> codec.directoryHandleFromDigest(
            null,
            FileDirectoryIdentityMode.LEGACY_HYBRID
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> codec.directoryHandleFromDigest(
            "a".repeat(63),
            FileDirectoryIdentityMode.LEGACY_HYBRID
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> codec.directoryHandleFromDigest(
            "g".repeat(64),
            FileDirectoryIdentityMode.LEGACY_HYBRID
        )).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void projectedKeysetCursorIsSignedAndBoundToItsProjectionContext() {
        UnifiedFileOpaqueCodec codec = new UnifiedFileOpaqueCodec();
        String context = "projection:7:entries:ldh_example:100";
        String state = "K1|FILE|bW9kZWwucnZ0|99123";

        String cursor = codec.keysetCursor(NAMESPACE, context, state);

        assertThat(codec.keysetState(NAMESPACE, context, cursor)).isEqualTo(state);
        assertThatThrownBy(() -> codec.keysetState(
            NAMESPACE,
            "projection:8:entries:ldh_example:100",
            cursor
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> codec.keysetState(
            NAMESPACE,
            context,
            cursor.substring(0, cursor.length() - 1) + "A"
        )).isInstanceOf(IllegalArgumentException.class);
    }
}
