package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

class NasCandidateQueryReferenceTest {
    @Test
    void independentReferenceRetainsTheNativeOldJoinOrderAndEveryNonAmbiguityGate() throws Exception {
        try (var input = new ClassPathResource("nas-candidates/v106-stats.sql").getInputStream()) {
            String old = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(old).containsPattern("(?m)^SELECT STRAIGHT_JOIN");
            String reference = NasCandidateQueryMysqlIntegrationTest.referenceSql(old);
            assertThat(reference).startsWith("SELECT STRAIGHT_JOIN f.id, f.project_id,");
            String nativeRelation = old.substring(old.indexOf("FROM data_file_source_bindings binding"), old.lastIndexOf("GROUP BY f.project_id"));
            String expectedRelation = nativeRelation.substring(0, nativeRelation.lastIndexOf("AND NOT EXISTS ("));
            assertThat(reference.substring(reference.indexOf("FROM data_file_source_bindings binding"))).isEqualTo(expectedRelation);
            assertThat(reference).contains("CASE", "END AS priority_rank");
        }
    }
}
