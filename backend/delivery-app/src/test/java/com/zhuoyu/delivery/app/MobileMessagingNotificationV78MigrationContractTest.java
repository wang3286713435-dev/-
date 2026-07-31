package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class MobileMessagingNotificationV78MigrationContractTest {

    private static final Path MIGRATION = Path.of(
        "src/main/resources/db/migration/V78__mobile_messaging_notification_outbox.sql"
    );

    @Test
    void createsProviderNeutralTransactionalOutboxWithoutMessageOrProviderSecrets()
        throws Exception {
        assertThat(MIGRATION).exists();
        String sql = Files.readString(MIGRATION);

        assertThat(sql)
            .contains("CREATE TABLE collab_mobile_notification_preferences")
            .contains("CREATE TABLE collab_message_notification_outbox")
            .contains("CREATE TABLE collab_message_notification_sources")
            .contains("subject_ciphertext")
            .contains("subject_cipher_version")
            .contains("recipient_episode")
            .contains("notification_type")
            .contains("active_merge_key")
            .contains("latest_message_id")
            .contains("available_at")
            .contains("lease_owner")
            .contains("lease_expires_at")
            .contains("uk_collab_notification_source")
            .contains("uk_collab_notification_active_merge")
            .contains("chk_collab_notification_type")
            .contains("chk_collab_notification_status")
            .doesNotContain("body_text")
            .doesNotContain("phone_number")
            .doesNotContain("openid")
            .doesNotContain("access_token")
            .doesNotContain("app_secret");
    }
}
