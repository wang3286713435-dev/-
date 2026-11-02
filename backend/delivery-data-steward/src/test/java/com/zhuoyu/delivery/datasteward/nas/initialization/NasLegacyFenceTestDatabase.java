package com.zhuoyu.delivery.datasteward.nas.initialization;

import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** In-memory unit-test fixture only; MySQL integration tests own the cross-connection lock contract. */
public final class NasLegacyFenceTestDatabase implements AutoCloseable {
    public final NamedParameterJdbcTemplate jdbc;
    public final DataSourceTransactionManager manager;
    public final TransactionTemplate transaction;

    public NasLegacyFenceTestDatabase(long project) {
        var source = new DriverManagerDataSource("jdbc:h2:mem:nas-fence-fixture-" + UUID.randomUUID()
            + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new NamedParameterJdbcTemplate(source) {
            @Override public <T> java.util.List<T> queryForList(String sql, Map<String, ?> parameters, Class<T> type) {
                // H2 has no FOR SHARE. Use its stronger exclusive lock, never remove the locking read.
                return super.queryForList(sql.replace("FOR SHARE", "FOR UPDATE"), parameters, type);
            }
        };
        manager = new DataSourceTransactionManager(source);
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        jdbc.getJdbcTemplate().execute("CREATE TABLE core_projects(id BIGINT PRIMARY KEY)");
        jdbc.getJdbcTemplate().update("INSERT INTO core_projects(id) VALUES (?)", project);
        jdbc.getJdbcTemplate().execute("""
            CREATE TABLE data_nas_initialization_runs (
                run_handle VARCHAR(40) PRIMARY KEY, project_id BIGINT NOT NULL, status VARCHAR(24) NOT NULL,
                active_project_id BIGINT GENERATED ALWAYS AS (
                    CASE WHEN status IN ('QUEUED','RUNNING','PAUSING','PAUSED') THEN project_id ELSE NULL END
                ), UNIQUE(active_project_id)
            )
            """);
    }

    @Override public void close() { jdbc.getJdbcTemplate().execute("SHUTDOWN"); }
}
