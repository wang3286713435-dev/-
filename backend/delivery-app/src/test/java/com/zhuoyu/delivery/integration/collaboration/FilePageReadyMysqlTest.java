package com.zhuoyu.delivery.integration.collaboration;

import static org.assertj.core.api.Assertions.assertThat;

import com.zhuoyu.delivery.shared.contract.file.FileDirectoryIdentityMode;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

class FilePageReadyMysqlTest {
    @Test
    @EnabledIfEnvironmentVariable(named = "MYSQL_READY_PROJECTION_URL", matches = "jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/ifc_ready_page")
    void onlyTheCurrentCompleteSameProjectRevisionReceivesTheReadyHint() {
        var db = new DriverManagerDataSource(System.getenv("MYSQL_READY_PROJECTION_URL"),
            System.getenv("BIM_LW_V2_TEST_USERNAME"), System.getenv("BIM_LW_V2_TEST_PASSWORD"));
        var jdbc = new JdbcTemplate(db);
        assertThat(jdbc.queryForObject(
            "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()", Integer.class)).isZero();
        new ResourceDatabasePopulator(new ClassPathResource("bim/ifc-ready-page-private-mysql.sql")).execute(db);
        var codec = new UnifiedFileOpaqueCodec();
        var adapter = new DataHubUnifiedFileQueryGatewayAdapter(new NamedParameterJdbcTemplate(db), codec);
        var mode = FileDirectoryIdentityMode.CANONICAL;
        String file = codec.fileHandle("00000000-0000-0000-0000-000000000017", mode);
        String revision = codec.revisionHandle("a".repeat(32), 23L, mode);
        var selected = Map.of(file, revision);
        assertThat(adapter.readyFileRevisions(1L, mode, selected)).isEqualTo(selected);
        assertThat(adapter.readyFileRevisions(2L, mode, selected)).isEmpty();
        assertThat(adapter.readyFileRevisions(1L, mode, Map.of(file, codec.revisionHandle("a".repeat(32), 24L, mode)))).isEmpty();
        jdbc.update("UPDATE visualization_bim_lw_artifact_slots SET verification_status='PENDING' WHERE slot_code='PROPERTIES'");
        assertThat(adapter.readyFileRevisions(1L, mode, selected)).isEmpty();
        jdbc.update("UPDATE visualization_bim_lw_artifact_slots SET verification_status='VERIFIED' WHERE slot_code='PROPERTIES'");
        jdbc.update("DELETE FROM visualization_bim_lw_component_projection_rows");
        assertThat(adapter.readyFileRevisions(1L, mode, selected)).isEmpty();
    }
}
