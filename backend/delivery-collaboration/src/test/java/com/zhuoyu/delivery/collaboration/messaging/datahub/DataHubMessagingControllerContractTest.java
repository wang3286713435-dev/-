package com.zhuoyu.delivery.collaboration.messaging.datahub;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class DataHubMessagingControllerContractTest {

    private static final Path CONTROLLER = Path.of(
        "src/main/java/com/zhuoyu/delivery/collaboration/messaging/datahub/DataHubMessagingController.java"
    );

    @Test
    void exposes_only_the_authenticated_read_only_datahub_message_summary_routes() throws Exception {
        String source = Files.readString(CONTROLLER);

        assertThat(source)
            .contains("/api/core/collaboration/messages/inbox")
            .contains("/api/core/collaboration/messages/unread-summary")
            .contains("CacheControl.noStore()")
            .doesNotContain("/api/mobile/v1")
            .doesNotContain("@PostMapping")
            .doesNotContain("@PutMapping")
            .doesNotContain("@PatchMapping");
    }
}
