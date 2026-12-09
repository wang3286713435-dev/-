package com.zhuoyu.delivery.integration.collaboration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.collaboration.file.RelatedFilesGateway;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class DataHubRelatedFilesGatewayAdapterTest {

    private static final long PROJECT_ID = 505L;
    private static final String UUID_A = "11111111-1111-1111-1111-111111111111";
    private static final String UUID_B = "22222222-2222-2222-2222-222222222222";
    private static final String UUID_C = "33333333-3333-3333-3333-333333333333";
    private static final String UUID_OTHER = "44444444-4444-4444-4444-444444444444";

    private JdbcTemplate jdbc;
    private DataHubRelatedFilesGatewayAdapter adapter;

    @BeforeEach
    void setUp() {
        var ds = new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
            "sa",
            ""
        );
        jdbc = new JdbcTemplate(ds);
        adapter = new DataHubRelatedFilesGatewayAdapter(
            new NamedParameterJdbcTemplate(ds),
            new UnifiedFileOpaqueCodec()
        );
        jdbc.execute("CREATE TABLE core_projects (id BIGINT PRIMARY KEY, deleted TINYINT)");
        jdbc.execute("CREATE TABLE data_project_storage_workspaces (project_id BIGINT PRIMARY KEY, namespace_key VARCHAR(64), storage_mode VARCHAR(32), deleted TINYINT, delete_token BIGINT)");
        jdbc.execute("CREATE TABLE data_nas_directory_records (id BIGINT PRIMARY KEY, project_id BIGINT, parent_id BIGINT, relative_path VARCHAR(1024), display_name VARCHAR(255), root_node TINYINT, status VARCHAR(32), deleted TINYINT, delete_token BIGINT)");
        jdbc.execute("CREATE TABLE data_file_resources (id BIGINT PRIMARY KEY, project_id BIGINT, asset_uuid VARCHAR(64), original_name VARCHAR(255), logical_directory_id BIGINT, logical_path VARCHAR(1024), process_status VARCHAR(32), logical_quarantine_record_id BIGINT, deleted TINYINT, delete_token BIGINT)");
        jdbc.execute("CREATE TABLE collab_related_files (project_id BIGINT NOT NULL, first_file_id BIGINT NOT NULL, second_file_id BIGINT NOT NULL, PRIMARY KEY (project_id, first_file_id, second_file_id))");

        jdbc.update("INSERT INTO core_projects VALUES (505, 0), (506, 0)");
        jdbc.update("INSERT INTO data_project_storage_workspaces VALUES (505, ?, 'OBJECT_PRIMARY', 0, 0), (506, ?, 'OBJECT_PRIMARY', 0, 0)",
            "a".repeat(32), "b".repeat(32));
        jdbc.update("INSERT INTO data_nas_directory_records VALUES (1, 505, NULL, '', '根目录', 1, 'ACTIVE', 0, 0)");
        jdbc.update("INSERT INTO data_nas_directory_records VALUES (2, 505, 1, 'models', '模型', 0, 'ACTIVE', 0, 0)");
        jdbc.update("INSERT INTO data_file_resources VALUES (10, 505, ?, '主模型.ifc', 2, 'models/主模型.ifc', 'ACTIVE', NULL, 0, 0)", UUID_A);
        jdbc.update("INSERT INTO data_file_resources VALUES (20, 505, ?, '结构图.pdf', 1, '结构图.pdf', 'ACTIVE', NULL, 0, 0)", UUID_B);
        jdbc.update("INSERT INTO data_file_resources VALUES (30, 505, ?, '计算书.docx', 2, 'models/计算书.docx', 'ACTIVE', NULL, 0, 0)", UUID_C);
        jdbc.update("INSERT INTO data_file_resources VALUES (40, 506, ?, '他项目.pdf', NULL, '他项目.pdf', 'ACTIVE', NULL, 0, 0)", UUID_OTHER);
    }

    @Test
    void normalizesPairSymmetricallyPaginatesWithOpaqueCursorAndRemovesIdempotently() {
        String idA = "cfh_" + UUID_A;
        String idB = "cfh_" + UUID_B;
        String idC = "cfh_" + UUID_C;

        // Add B->A (reverse order) and A->C (forward order) and duplicate B->A
        adapter.add(PROJECT_ID, idB, idA);
        adapter.add(PROJECT_ID, idB, idA);
        adapter.add(PROJECT_ID, idA, idC);

        Integer pairCount = jdbc.queryForObject(
            "SELECT COUNT(*) FROM collab_related_files WHERE project_id = 505",
            Integer.class
        );
        assertThat(pairCount).isEqualTo(2);
        Long firstOfAB = jdbc.queryForObject(
            "SELECT first_file_id FROM collab_related_files WHERE project_id = 505 AND second_file_id = 20",
            Long.class
        );
        assertThat(firstOfAB).isEqualTo(10L);

        // Page 1 of A with limit=1
        RelatedFilesGateway.RelatedFilesPage page1 = adapter.list(PROJECT_ID, idA, true, 1, null);
        assertThat(page1.editable()).isTrue();
        assertThat(page1.files()).containsExactly(
            new RelatedFilesGateway.RelatedFileLink(idB, "结构图.pdf", "根目录")
        );
        assertThat(page1.nextCursor()).startsWith("ufc_");

        // Page 2 of A
        RelatedFilesGateway.RelatedFilesPage page2 = adapter.list(PROJECT_ID, idA, true, 1, page1.nextCursor());
        assertThat(page2.files()).containsExactly(
            new RelatedFilesGateway.RelatedFileLink(idC, "计算书.docx", "根目录 / 模型")
        );
        assertThat(page2.nextCursor()).isNull();

        // Symmetric view from B sees A
        RelatedFilesGateway.RelatedFilesPage fromB = adapter.list(PROJECT_ID, idB, false, 20, null);
        assertThat(fromB.editable()).isFalse();
        assertThat(fromB.files()).containsExactly(
            new RelatedFilesGateway.RelatedFileLink(idA, "主模型.ifc", "根目录 / 模型")
        );

        // Remove A-B from either side and ensure idempotent second remove
        adapter.remove(PROJECT_ID, idA, idB);
        adapter.remove(PROJECT_ID, idB, idA);
        RelatedFilesGateway.RelatedFilesPage afterRemove = adapter.list(PROJECT_ID, idA, true, 20, null);
        assertThat(afterRemove.files()).extracting(RelatedFilesGateway.RelatedFileLink::fileId)
            .containsExactly(idC);
    }

    @Test
    void rejectsCrossProjectFilesInvalidCursorAndSelfLinks() {
        String idA = "cfh_" + UUID_A;
        String idOther = "cfh_" + UUID_OTHER;

        assertThatThrownBy(() -> adapter.add(PROJECT_ID, idA, idOther))
            .isInstanceOfSatisfying(BusinessException.class, failure ->
                assertThat(failure.getStatus()).isEqualTo(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> adapter.add(PROJECT_ID, idA, idA))
            .isInstanceOfSatisfying(BusinessException.class, failure -> {
                assertThat(failure.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                assertThat(failure.getCode()).isEqualTo("FILE_ACCESS_CONTEXT_INVALID");
            });

        assertThatThrownBy(() -> adapter.list(PROJECT_ID, idA, true, 20, "ufc_tampered"))
            .isInstanceOfSatisfying(BusinessException.class, failure -> {
                assertThat(failure.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                assertThat(failure.getCode()).isEqualTo("FILE_ACCESS_CONTEXT_INVALID");
            });
    }
}
