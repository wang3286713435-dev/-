package com.zhuoyu.delivery.datasteward.storage.cleanup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class JdbcNasCopyCleanupKeyRetirementTest {
    @Test
    void missingRetirementMetadataFailsClosedWithoutLeakingSql() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:ncc-unavailable-" + UUID.randomUUID()
            + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var resolver = new JdbcNasCopyCleanupKeyRetirement(new NamedParameterJdbcTemplate(source));
        assertThatThrownBy(() -> resolver.retired("MINIO","cleanup-fixture","private/key"))
            .hasFieldOrPropertyWithValue("code","NAS_COPY_RETIREMENT_UNAVAILABLE")
            .hasNoCause().satisfies(failure -> assertThat(failure.getMessage()).doesNotContain("SELECT", "private/key"));
    }

    @Test
    void onlyACompletedExactKeyReceiptMarksAMirrorKeyRetired() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:ncc-retired-" + UUID.randomUUID()
            + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(source);
        jdbc.execute("""
            CREATE TABLE data_nas_copy_cleanup_items(
                key_digest CHAR(64),provider VARCHAR(32),bucket VARCHAR(255),object_key VARCHAR(1024),status VARCHAR(24))
            """);
        String key = "private/中文-key";
        jdbc.update("INSERT INTO data_nas_copy_cleanup_items VALUES (?,?,?,?,?)",
            NasCopyCleanupPolicy.keyDigest("MINIO","cleanup-fixture",key),"MINIO","cleanup-fixture",key,"OUTCOME_UNKNOWN");
        var resolver = new JdbcNasCopyCleanupKeyRetirement(new NamedParameterJdbcTemplate(source));
        assertThat(resolver.retired("MINIO","cleanup-fixture",key)).isFalse();
        jdbc.update("UPDATE data_nas_copy_cleanup_items SET status='ABSENT_CONFIRMED'");
        assertThat(resolver.retired("MINIO","cleanup-fixture",key)).isTrue();
        assertThat(resolver.retired("MINIO","cleanup-fixture",key+"-new")).isFalse();
    }
}
