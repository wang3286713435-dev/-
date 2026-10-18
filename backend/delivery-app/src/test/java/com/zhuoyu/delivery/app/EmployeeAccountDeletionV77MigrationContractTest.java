package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class EmployeeAccountDeletionV77MigrationContractTest {

    private static final Path MIGRATION = Path.of(
        "src/main/resources/db/migration/V77__employee_account_deletion_identity.sql"
    );

    @Test
    void migrationPreservesDeletedIdentityAndOnlyReleasesTheActiveNamespace() throws Exception {
        assertThat(MIGRATION).exists();
        String sql = Files.readString(MIGRATION);

        assertThat(sql)
            .contains("ADD COLUMN delete_token BIGINT NOT NULL DEFAULT 0")
            .contains("SET delete_token = id")
            .contains("DROP INDEX uk_core_users_username")
            .contains("DROP INDEX uk_core_users_phone_number")
            .contains("UNIQUE KEY uk_core_users_username_token (username, delete_token)")
            .contains("UNIQUE KEY uk_core_users_phone_number_token (phone_number, delete_token)")
            .contains("CONSTRAINT chk_core_users_delete_token")
            .doesNotContain("SET username =")
            .doesNotContain("SET phone_number = NULL");
    }
}
