package com.zhuoyu.delivery.app;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class NasCandidateQueryMembershipSqlTest {
    @Test
    void membershipProjectionKeepsTheProductionJoinStrategyAndEveryGate() {
        String relation = "FROM (\nSELECT project_id FROM authorized_projects\n) upr "
            + "JOIN data_file_source_bindings binding ON binding.project_id=upr.project_id "
            + "JOIN data_file_resources f ON f.id=binding.file_id "
            + "WHERE binding.source_state='SOURCE_ACTIVE' AND ambiguous_file.file_id IS NULL ";
        String query = "SELECT STRAIGHT_JOIN f.project_id,COUNT(1) " + relation + "GROUP BY f.project_id";
        assertThat(NasCandidateQueryMysqlIntegrationTest.membership(query))
            .isEqualTo("SELECT DISTINCT STRAIGHT_JOIN f.id " + relation);
    }
}
