package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhuoyu.delivery.datasteward.asset.repository.AssetQualityRepository;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLTimeoutException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@EnabledIfEnvironmentVariable(named="PROJECT_QUALITY_SCALE_ROWS",matches="[0-9]+")
class AssetQualityScaleMysqlIntegrationTest {
    private static final long ACTOR=9_200_000_001L;
    private static final long PROJECT=9_200_000_002L;

    @Test
    void coveringIndexPreservesRowsAndBoundsScopedAndGlobalQualityQueries() throws Exception {
        int rows=Integer.parseInt(System.getenv("PROJECT_QUALITY_SCALE_ROWS"));
        assertThat(rows).isBetween(1_000_000,32_000_000);
        String url=System.getenv("PROJECT_READY_MYSQL_URL");
        String container=System.getenv("PROJECT_READY_MYSQL_CONTAINER_ID");
        if(url==null||!url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]{5}/mysql(?:\\?.*)?")
            ||container==null||!container.matches("[a-f0-9]{64}"))throw new IllegalStateException("Owned loopback MySQL required");
        var admin=new JdbcTemplate(new DriverManagerDataSource(url,"root",""));
        assertThat(admin.queryForObject("SELECT @@hostname",String.class)).isEqualTo(container.substring(0,12));
        String schema="project_ready_"+UUID.randomUUID().toString().replace("-","");
        admin.execute("CREATE DATABASE `"+schema+"` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        try {
            var source=new DriverManagerDataSource(url.replace("/mysql","/"+schema),"root","");
            var jdbc=new JdbcTemplate(source);
            createQueryEquivalentFixture(jdbc);
            Flyway.configure().dataSource(source).locations("classpath:db/migration").baselineVersion("107").load().baseline();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_asset_scan_candidates",Long.class)).isZero();
            jdbc.update("INSERT INTO core_users(id,username,password_hash,display_name,status) VALUES (?,'isolated-quality-scale','not-a-login-credential','Scale fixture','ACTIVE')",ACTOR);
            jdbc.update("INSERT INTO core_projects(id,code,name,industry_type,asset_source) VALUES (?,'SCALE-A','Scale A','TEST','NAS_REAL'),(?,'SCALE-B','Scale B','TEST','NAS_REAL')",PROJECT,PROJECT+1);
            jdbc.update("INSERT INTO core_user_project_roles(user_id,project_id,role_id) SELECT ?,?,id FROM core_roles WHERE code='PROJECT_ADMIN' AND deleted=0",ACTOR,PROJECT);
            jdbc.execute("CREATE TABLE quality_scale_digits(n INT PRIMARY KEY)");
            jdbc.execute("INSERT INTO quality_scale_digits VALUES (0),(1),(2),(3),(4),(5),(6),(7),(8),(9)");
            String numbers="SELECT a.n+10*b.n+100*c.n+1000*d.n+10000*e.n AS n FROM quality_scale_digits a CROSS JOIN quality_scale_digits b CROSS JOIN quality_scale_digits c CROSS JOIN quality_scale_digits d CROSS JOIN quality_scale_digits e";
            jdbc.update("INSERT INTO data_asset_scan_tasks(id,root_code,root_path,project_id,status,created_by) SELECT 20000+n,'QUALITY-SCALE','fixture://quality-scale',?,'SUCCEEDED',? FROM ("+numbers+") numbers WHERE n<7500",PROJECT,ACTOR);
            long expected=0;
            var inserts=new NamedParameterJdbcTemplate(jdbc);
            for(int base=0;base<rows;base+=100_000) {
                int batch=Math.min(100_000,rows-base);
                inserts.update("""
                    INSERT INTO data_asset_scan_candidates(id,scan_task_id,matched_project_id,
                        review_status,deleted,delete_token)
                    SELECT n+:firstId,20000+MOD(n+:firstId,7500),
                        CASE WHEN MOD(n+:firstId,20)<19 THEN :projectId ELSE :otherProjectId END,
                        'PENDING',0,0
                    FROM (
                    """+numbers+") numbers WHERE n<:batch ORDER BY n",
                    new MapSqlParameterSource("firstId",base+1).addValue("projectId",PROJECT)
                        .addValue("otherProjectId",PROJECT+1).addValue("batch",batch));
                for(int n=base+1;n<=base+batch;n++)if(n%20<19)expected++;
            }
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM data_asset_scan_candidates",Long.class)).isEqualTo(rows);
            var baselineJdbc=new JdbcTemplate(source);
            baselineJdbc.setQueryTimeout(3);
            var baseline=new NamedParameterJdbcTemplate(baselineJdbc);
            var parameters=new MapSqlParameterSource("userId",ACTOR).addValue("projectId",PROJECT);
            String oldSql="""
                SELECT COUNT(1) FROM data_asset_scan_candidates c
                JOIN data_asset_scan_tasks t ON t.id=c.scan_task_id AND t.deleted=0
                LEFT JOIN core_projects p ON p.id=c.matched_project_id AND p.deleted=0
                LEFT JOIN core_user_project_roles upr ON upr.project_id=c.matched_project_id AND upr.user_id=:userId AND upr.deleted=0
                WHERE c.deleted=0 AND c.review_status='PENDING'
                  AND ((c.matched_project_id IS NOT NULL AND upr.id IS NOT NULL) OR (c.matched_project_id IS NULL AND t.created_by=:userId))
                  AND c.matched_project_id=:projectId
                """;
            long baselineStart=System.nanoTime();
            boolean baselineTimedOut=false;
            try {assertThat(baseline.queryForObject(oldSql,parameters,Long.class)).isEqualTo(expected);}
            catch(DataAccessException failure) {
                Throwable cause=failure;
                while(cause.getCause()!=null)cause=cause.getCause();
                if(!(cause instanceof SQLTimeoutException)&&!cause.getClass().getSimpleName().contains("Timeout"))throw failure;
                baselineTimedOut=true;
            }
            long baselineMs=(System.nanoTime()-baselineStart)/1_000_000;
            String before=digestRows(source);
            var history=jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history ORDER BY installed_rank");
            long indexStart=System.nanoTime();
            var migration=Flyway.configure().dataSource(source).locations("classpath:db/migration").target("108").load().migrate();
            long indexMs=(System.nanoTime()-indexStart)/1_000_000;
            assertThat(migration.migrationsExecuted).isEqualTo(1);
            assertThat(digestRows(source)).isEqualTo(before);
            assertThat(jdbc.queryForList("SELECT version,checksum,success FROM flyway_schema_history WHERE CAST(version AS UNSIGNED)<=107 ORDER BY installed_rank")).isEqualTo(history);
            var bounded=new JdbcTemplate(source);bounded.setQueryTimeout(15);
            var probe=new QueryProbe(bounded);
            var repository=new AssetQualityRepository(probe);
            long started=System.nanoTime();
            assertThat(repository.countPendingReviewCandidates(ACTOR,PROJECT,null)).isEqualTo(expected);
            long scopedMs=(System.nanoTime()-started)/1_000_000;
            String scopedPlan=probe.plan();
            started=System.nanoTime();
            assertThat(repository.countPendingReviewCandidates(ACTOR,null,null)).isEqualTo(expected);
            long globalMs=(System.nanoTime()-started)/1_000_000;
            String globalPlan=probe.plan();
            started=System.nanoTime();
            assertThat(repository.topRiskProjects(ACTOR,PROJECT,null,10))
                .extracting(risk->risk.pendingReviewCount()).containsExactly(expected);
            long scopedRiskMs=(System.nanoTime()-started)/1_000_000;
            String scopedRiskPlan=probe.plan();
            started=System.nanoTime();
            assertThat(repository.topRiskProjects(ACTOR,null,null,10))
                .extracting(risk->risk.pendingReviewCount()).containsExactly(expected);
            long globalRiskMs=(System.nanoTime()-started)/1_000_000;
            String globalRiskPlan=probe.plan();
            var receipt=new LinkedHashMap<String,Object>();
            receipt.put("fixtureType","SYNTHETIC_QUERY_EQUIVALENT_COMPACT_NOT_FORMAL_CLONE");
            receipt.put("engineVersion",jdbc.queryForObject("SELECT VERSION()",String.class));
            receipt.put("rows",rows);receipt.put("matchingRows",expected);receipt.put("baselineTimedOut",baselineTimedOut);
            receipt.put("baselineMs",baselineMs);receipt.put("indexMs",indexMs);receipt.put("scopedMs",scopedMs);receipt.put("globalMs",globalMs);
            receipt.put("scopedRiskMs",scopedRiskMs);receipt.put("globalRiskMs",globalRiskMs);
            receipt.put("originalRowsSha256",before);receipt.put("originalRowsUnchanged",true);receipt.put("oldHistoryUnchanged",true);
            receipt.put("scopedPlan",new ObjectMapper().readTree(scopedPlan));receipt.put("globalPlan",new ObjectMapper().readTree(globalPlan));
            receipt.put("scopedRiskPlan",new ObjectMapper().readTree(scopedRiskPlan));receipt.put("globalRiskPlan",new ObjectMapper().readTree(globalRiskPlan));
            Files.createDirectories(Path.of("target/surefire-reports"));
            Files.writeString(Path.of("target/surefire-reports/quality-scale-result.json"),new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(receipt));
            assertThat(scopedMs).isLessThan(10_000);
            assertThat(globalMs).isLessThan(10_000);
            assertThat(scopedRiskMs).isLessThan(10_000);
            assertThat(globalRiskMs).isLessThan(10_000);
            assertCovered(scopedPlan);assertCovered(globalPlan);
            assertCovered(scopedRiskPlan);assertCovered(globalRiskPlan);
        } finally {admin.execute("DROP DATABASE `"+schema+"`");}
    }

    private static void createQueryEquivalentFixture(JdbcTemplate jdbc) {
        jdbc.execute("""
            CREATE TABLE core_users (
                id BIGINT PRIMARY KEY, username VARCHAR(128), password_hash VARCHAR(255),
                display_name VARCHAR(128), status VARCHAR(32)
            ) ENGINE=InnoDB
            """);
        jdbc.execute("""
            CREATE TABLE core_projects (
                id BIGINT PRIMARY KEY, code VARCHAR(128), name VARCHAR(255), industry_type VARCHAR(32),
                asset_source VARCHAR(32), deleted TINYINT NOT NULL DEFAULT 0
            ) ENGINE=InnoDB
            """);
        jdbc.execute("""
            CREATE TABLE core_roles (
                id BIGINT PRIMARY KEY, code VARCHAR(128), deleted TINYINT NOT NULL DEFAULT 0
            ) ENGINE=InnoDB
            """);
        jdbc.execute("INSERT INTO core_roles(id,code) VALUES (1,'PROJECT_ADMIN')");
        jdbc.execute("""
            CREATE TABLE core_user_project_roles (
                id BIGINT PRIMARY KEY AUTO_INCREMENT, user_id BIGINT NOT NULL,
                project_id BIGINT NOT NULL, role_id BIGINT NOT NULL, deleted TINYINT NOT NULL DEFAULT 0,
                INDEX idx_quality_fixture_membership(user_id,project_id,deleted)
            ) ENGINE=InnoDB
            """);
        jdbc.execute("""
            CREATE TABLE data_asset_scan_tasks (
                id BIGINT PRIMARY KEY, root_code VARCHAR(64), root_path VARCHAR(255), project_id BIGINT,
                status VARCHAR(32), created_by BIGINT, deleted TINYINT NOT NULL DEFAULT 0
            ) ENGINE=InnoDB
            """);
        jdbc.execute("""
            CREATE TABLE data_file_resources (
                id BIGINT PRIMARY KEY, project_id BIGINT, checksum VARCHAR(64), confidence_level VARCHAR(32),
                discipline VARCHAR(32), version_no VARCHAR(64), storage_uri VARCHAR(255), size_bytes BIGINT,
                deleted TINYINT NOT NULL DEFAULT 0, INDEX idx_quality_fixture_file_project(project_id)
            ) ENGINE=InnoDB
            """);
        // Preserve the counted columns and existing access paths, without unrelated file payload.
        jdbc.execute("""
            CREATE TABLE data_asset_scan_candidates (
                id BIGINT PRIMARY KEY, scan_task_id BIGINT NOT NULL, matched_project_id BIGINT,
                review_status VARCHAR(32) NOT NULL, deleted TINYINT NOT NULL DEFAULT 0,
                delete_token BIGINT NOT NULL DEFAULT 0,
                INDEX idx_asset_candidate_project(matched_project_id),
                INDEX idx_asset_candidate_review(review_status),
                INDEX idx_asset_candidate_scan(scan_task_id),
                CONSTRAINT fk_quality_fixture_scan FOREIGN KEY(scan_task_id) REFERENCES data_asset_scan_tasks(id)
            ) ENGINE=InnoDB
            """);
    }

    private static String digestRows(DriverManagerDataSource source) throws Exception {
        var jdbc=new JdbcTemplate(source);
        var columns=jdbc.queryForList("SELECT COLUMN_NAME FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='data_asset_scan_candidates' ORDER BY ORDINAL_POSITION",String.class);
        assertThat(columns).allMatch(c->c.matches("[a-zA-Z_][a-zA-Z0-9_]*"));
        String sql="SELECT SHA2(CAST(JSON_ARRAY("+String.join(",",columns.stream().map(c->"`"+c+"`").toList())+") AS CHAR),256) FROM data_asset_scan_candidates ORDER BY id";
        var digest=MessageDigest.getInstance("SHA-256");
        try(var connection=source.getConnection();var statement=connection.createStatement(ResultSet.TYPE_FORWARD_ONLY,ResultSet.CONCUR_READ_ONLY)) {
            statement.setFetchSize(Integer.MIN_VALUE);
            try(var result=statement.executeQuery(sql)) {while(result.next())digest.update(result.getString(1).getBytes(StandardCharsets.US_ASCII));}
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void assertCovered(String json) throws Exception {
        var tables=new ArrayList<JsonNode>();collectTables(new ObjectMapper().readTree(json),tables);
        assertThat(tables).isNotEmpty().allSatisfy(table->{
            assertThat(table.path("key").asText()).isEqualTo("idx_asset_candidate_quality_project");
            assertThat(table.path("using_index").asBoolean()).isTrue();
        });
    }

    private static void collectTables(JsonNode node,List<JsonNode> tables) {
        if(node.isObject()&&List.of("c","data_asset_scan_candidates").contains(node.path("table_name").asText()))tables.add(node);
        node.elements().forEachRemaining(child->collectTables(child,tables));
    }

    private static final class QueryProbe extends NamedParameterJdbcTemplate {
        private String query;
        private SqlParameterSource parameters;
        QueryProbe(JdbcTemplate jdbc){super(jdbc);}
        @Override public <T> T queryForObject(String sql,SqlParameterSource params,Class<T> type) {
            query=sql;parameters=params;return super.queryForObject(sql,params,type);
        }
        @Override public <T> List<T> query(String sql,SqlParameterSource params,RowMapper<T> mapper) {
            query=sql;parameters=params;return super.query(sql,params,mapper);
        }
        String plan(){return super.queryForObject("EXPLAIN FORMAT=JSON "+query,parameters,String.class);}
    }
}
