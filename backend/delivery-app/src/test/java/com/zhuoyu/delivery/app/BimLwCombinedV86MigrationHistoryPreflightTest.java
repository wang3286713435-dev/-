package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.app.migration.M3y5a2V60MigrationPreflight;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Set;
import javax.sql.DataSource;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;

class BimLwCombinedV86MigrationHistoryPreflightTest {

    @Test
    void acceptsTheFormalV81StartingPoint() throws Exception {
        assertThatCode(() -> preflight().validate(history(81L, Set.of(81L))))
            .doesNotThrowAnyException();
    }

    @Test
    void rejectsABaselineRowMasqueradingAsTheFormalV81Migration()
        throws Exception {
        assertThatThrownBy(() -> preflight().validate(historyWithOverride(
            81L,
            81L,
            "BASELINE",
            "<< Flyway Baseline >>",
            true
        )))
            .isInstanceOf(FlywayException.class)
            .hasMessageContaining(
                M3y5a2V60MigrationPreflight.COMBINED_V86_BLOCK_CODE
            )
            .hasMessageContaining("invalidHistoryVersion=81");
    }

    @Test
    void rejectsAValidSqlRowWithTheWrongV82ScriptName() throws Exception {
        assertThatThrownBy(() -> preflight().validate(historyWithOverride(
            82L,
            82L,
            "SQL",
            "V82__renamed_or_forged.sql",
            true
        )))
            .isInstanceOf(FlywayException.class)
            .hasMessageContaining(
                M3y5a2V60MigrationPreflight.COMBINED_V86_BLOCK_CODE
            )
            .hasMessageContaining("invalidHistoryVersion=82");
    }

    @Test
    void rejectsAnExactV86SqlRowThatWasNotSuccessful() throws Exception {
        assertThatThrownBy(() -> preflight().validate(historyWithOverride(
            86L,
            86L,
            "SQL",
            expectedScript(86L),
            false
        )))
            .isInstanceOf(FlywayException.class)
            .hasMessageContaining(
                M3y5a2V60MigrationPreflight.COMBINED_V86_BLOCK_CODE
            )
            .hasMessageContaining("invalidHistoryVersion=86");
    }

    @Test
    void acceptsAContiguousInterruptedUpgradeForSafeResume()
        throws Exception {
        assertThatCode(() -> preflight().validate(history(
            84L,
            Set.of(81L, 82L, 83L, 84L)
        ))).doesNotThrowAnyException();
    }

    @Test
    void acceptsTheCompleteCombinedV86History() throws Exception {
        assertThatCode(() -> preflight().validate(history(
            86L,
            Set.of(81L, 82L, 83L, 84L, 85L, 86L)
        ))).doesNotThrowAnyException();
    }

    @Test
    void rejectsACombinedHistoryThatSkippedTheFormalV81Baseline()
        throws Exception {
        assertThatThrownBy(() -> preflight().validate(history(
            86L,
            Set.of(82L, 83L, 84L, 85L, 86L)
        )))
            .isInstanceOf(FlywayException.class)
            .hasMessageContaining(
                M3y5a2V60MigrationPreflight.COMBINED_V86_BLOCK_CODE
            )
            .hasMessageContaining("invalidHistoryVersion=81");
    }

    @Test
    void rejectsTheMainParentV85HistoryThatNeverRanV82ToV84()
        throws Exception {
        assertThatThrownBy(() -> preflight().validate(history(
            85L,
            Set.of(81L, 85L)
        )))
            .isInstanceOf(FlywayException.class)
            .hasMessageContaining(
                M3y5a2V60MigrationPreflight.COMBINED_V86_BLOCK_CODE
            )
            .hasMessageContaining("invalidHistoryVersion=82");
    }

    @Test
    void rejectsTheFeatureParentV86HistoryThatNeverRanV85()
        throws Exception {
        assertThatThrownBy(() -> preflight().validate(history(
            86L,
            Set.of(81L, 82L, 83L, 84L, 86L)
        )))
            .isInstanceOf(FlywayException.class)
            .hasMessageContaining(
                M3y5a2V60MigrationPreflight.COMBINED_V86_BLOCK_CODE
            )
            .hasMessageContaining("invalidHistoryVersion=85");
    }

    private static M3y5a2V60MigrationPreflight preflight() {
        return new M3y5a2V60MigrationPreflight();
    }

    private static DataSource history(
        long latest,
        Set<Long> installedCombinedVersions
    ) throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(anyString())).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0, String.class);
            long value;
            if (sql.contains("information_schema.tables")) {
                value = 1L;
            } else if (sql.contains("success = 0")) {
                value = 0L;
            } else if (sql.contains("MAX(CAST(version AS UNSIGNED))")) {
                value = latest;
            } else {
                value = installedCombinedVersions.stream()
                    .filter(version -> sql.contains(
                        "version = '" + version + "'"
                    ))
                    .count();
            }
            ResultSet result = mock(ResultSet.class);
            when(result.next()).thenReturn(true, false);
            when(result.getLong(1)).thenReturn(value);
            return result;
        });
        return dataSource;
    }

    private static DataSource historyWithOverride(
        long latest,
        long overrideVersion,
        String type,
        String script,
        boolean success
    ) throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(anyString())).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0, String.class);
            long value;
            if (sql.contains("information_schema.tables")) {
                value = 1L;
            } else if (sql.contains("success = 0")) {
                value = 0L;
            } else if (sql.contains("MAX(CAST(version AS UNSIGNED))")) {
                value = latest;
            } else {
                long requestedVersion = requestedVersion(sql);
                if (requestedVersion < 81L || requestedVersion > latest) {
                    value = 0L;
                } else {
                    String actualType = requestedVersion == overrideVersion
                        ? type
                        : "SQL";
                    String actualScript = requestedVersion == overrideVersion
                        ? script
                        : expectedScript(requestedVersion);
                    boolean actualSuccess = requestedVersion == overrideVersion
                        ? success
                        : true;
                    boolean checksExactMetadata = sql.contains(
                        "BINARY type = BINARY 'SQL'"
                    ) || sql.contains("script = '");
                    value = !checksExactMetadata
                        || ("SQL".equals(actualType)
                            && sql.contains("'" + actualScript + "'")
                            && actualSuccess)
                        ? 1L
                        : 0L;
                }
            }
            ResultSet result = mock(ResultSet.class);
            when(result.next()).thenReturn(true, false);
            when(result.getLong(1)).thenReturn(value);
            return result;
        });
        return dataSource;
    }

    private static long requestedVersion(String sql) {
        for (long version = 81L; version <= 86L; version++) {
            if (sql.contains("version = '" + version + "'")) {
                return version;
            }
        }
        return -1L;
    }

    private static String expectedScript(long version) {
        return switch ((int) version) {
            case 81 -> "V81__project_role_template_concurrency.sql";
            case 82 -> "V82__legacy_directory_projection.sql";
            case 83 -> "V83__bim_lw_v2_rollout_admission.sql";
            case 84 -> "V84__bim_lw_v2_exact_physical_source_binding.sql";
            case 85 -> "V85__project_contract_receivables.sql";
            case 86 -> "V86__bim_lw_v2_local_attempt_cleanup_ledger.sql";
            default -> throw new IllegalArgumentException(
                "Unexpected version " + version
            );
        };
    }
}
