package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class CollaborationFileManagerM1V97MigrationContractTest {

    private static final Path V97 = Path.of(
        "src/main/resources/db/migration/V97__collaboration_file_manager_m1.sql"
    );

    private static final Path V82 = Path.of(
        "src/main/resources/db/migration/V82__legacy_directory_projection.sql"
    );

    private static final List<String> M1_ROLE_CODES = List.of(
        "PROJECT_OWNER", "DISCIPLINE_LEAD", "PARTICIPANT",
        "REVIEWER", "DOCUMENT_CONTROLLER", "BIM_LEAD"
    );

    private static final List<String> M1_FILE_ACTIONS = List.of(
        "CREATE_DIR", "UPLOAD", "UPLOAD_VERSION", "COPY",
        "MOVE", "RENAME", "TRASH", "RESTORE"
    );

    private static final Pattern QUOTED_CODE = Pattern.compile("'([A-Z_]+)'");

    @Test
    void backfillsOnlyExactM1ActionsToEligibleActiveSystemRolesIdempotently() throws Exception {
        assertThat(V97).exists();
        String sql = Files.readString(V97);

        String actionMatrix = between(sql, "CROSS JOIN (", ") action");
        String roleMatrix = between(sql, "role.code IN (", ")");

        assertThat(quotedCodes(actionMatrix)).containsExactlyElementsOf(M1_FILE_ACTIONS);
        assertThat(quotedCodes(roleMatrix)).containsExactlyElementsOf(M1_ROLE_CODES);
        assertThat(sql)
            .contains("INSERT INTO collab_role_permissions")
            .contains("role.role_type = 'SYSTEM'")
            .contains("role.status = 'ACTIVE'")
            .contains("'FILE'")
            .contains("'PROJECT'")
            .contains("ON DUPLICATE KEY UPDATE")
            .contains("data_scope = 'PROJECT'")
            .doesNotContain("'OBSERVER'")
            .doesNotContain("'EXTERNAL_PARTICIPANT'")
            .doesNotContain("'SWITCH_CURRENT'")
            .doesNotContain("'ZIP'")
            .doesNotContain("core_role_permissions")
            .doesNotContain("core_user_project_roles")
            .doesNotContain("collab_member_roles")
            .doesNotContain("UPDATE collab_roles");
    }

    @Test
    void addsFailClosedRowVersionsWithoutReplacingV82DirectoryTriggers() throws Exception {
        String sql = Files.readString(V97);
        String v82 = Files.readString(V82);

        assertThat(sql)
            .contains("ALTER TABLE data_nas_directory_records")
            .contains("ADD COLUMN row_version BIGINT NOT NULL DEFAULT 0")
            .contains("CONSTRAINT chk_nas_directory_row_version CHECK (row_version >= 0)")
            .contains("ALTER TABLE data_nas_quarantine_records")
            .contains("CONSTRAINT chk_nas_quarantine_row_version CHECK (row_version >= 0)")
            .contains("CREATE TRIGGER trg_v97_directory_row_version")
            .contains("BEFORE UPDATE ON data_nas_directory_records")
            .contains("CREATE TRIGGER trg_v97_quarantine_row_version")
            .contains("BEFORE UPDATE ON data_nas_quarantine_records")
            .doesNotContain("DROP TRIGGER")
            .doesNotContain("DISABLE TRIGGER");
        assertThat(countOccurrences(sql, "SET NEW.row_version = OLD.row_version + 1"))
            .isEqualTo(2);
        assertThat(v82)
            .contains("CREATE TRIGGER trg_v82_directory_identity_immutable")
            .contains("BEFORE UPDATE ON data_nas_directory_records");
    }

    @Test
    void addsDirectoryCreateIdempotencyToExistingOperationLedgerOnly() throws Exception {
        String sql = Files.readString(V97);

        assertThat(sql)
            .contains("ALTER TABLE data_nas_operation_records")
            .contains("command_idempotency_key VARCHAR(128)")
            .contains("command_request_hash CHAR(64)")
            .contains("UNIQUE KEY uq_nas_operation_actor_idempotency")
            .doesNotContain("CREATE TABLE data_file_command")
            .doesNotContain("CREATE TABLE data_collaboration_file");
    }

    private static String between(String value, String start, String end) {
        int startIndex = value.indexOf(start);
        assertThat(startIndex).as("start marker %s", start).isNotNegative();
        int contentStart = startIndex + start.length();
        int endIndex = value.indexOf(end, contentStart);
        assertThat(endIndex).as("end marker %s", end).isGreaterThanOrEqualTo(contentStart);
        return value.substring(contentStart, endIndex);
    }

    private static List<String> quotedCodes(String value) {
        List<String> codes = new ArrayList<>();
        var matcher = QUOTED_CODE.matcher(value);
        while (matcher.find()) {
            codes.add(matcher.group(1));
        }
        return codes;
    }

    private static int countOccurrences(String value, String needle) {
        return (value.length() - value.replace(needle, "").length()) / needle.length();
    }
}
