package com.zhuoyu.delivery.visualization.bimlw.persistence;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import javax.sql.DataSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class BimLwV2TemporaryMetadataTransactionsTest {
    @ParameterizedTest
    @ValueSource(strings={"NO_AMBIENT", "SAME_RC", "READ_ONLY", "REPEATABLE_READ", "FOREIGN_DATASOURCE", "INCIDENTAL_RESOURCE", "NON_JDBC_MANAGER"})
    void onlyWritableSameDatasourceReadCommittedMayJoin(String scenario) throws Exception {
        var source = mock(DataSource.class);
        var manager = scenario.equals("NON_JDBC_MANAGER") ? mock(org.springframework.transaction.PlatformTransactionManager.class)
            : new DataSourceTransactionManager(source);
        var transaction = new BimLwV2TemporaryMetadataTransactions(new NamedParameterJdbcTemplate(source), manager);
        if (scenario.equals("SAME_RC")) {
            var connection = mock(java.sql.Connection.class);
            when(source.getConnection()).thenReturn(connection);
            when(connection.getAutoCommit()).thenReturn(true);
            when(connection.getTransactionIsolation()).thenReturn(TransactionDefinition.ISOLATION_READ_COMMITTED);
            var caller = new org.springframework.transaction.support.TransactionTemplate(manager);
            caller.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            caller.executeWithoutResult(status -> assertThatCode(transaction::validateAmbient).doesNotThrowAnyException());
            verify(source).getConnection();
            return;
        }
        boolean active = !scenario.equals("NO_AMBIENT");
        TransactionSynchronizationManager.setActualTransactionActive(active);
        TransactionSynchronizationManager.setCurrentTransactionReadOnly(scenario.equals("READ_ONLY"));
        TransactionSynchronizationManager.setCurrentTransactionIsolationLevel(scenario.equals("REPEATABLE_READ")
            ? TransactionDefinition.ISOLATION_REPEATABLE_READ : TransactionDefinition.ISOLATION_READ_COMMITTED);
        if (active && !scenario.equals("FOREIGN_DATASOURCE")) TransactionSynchronizationManager.bindResource(source,
            new org.springframework.jdbc.datasource.ConnectionHolder(mock(java.sql.Connection.class)));
        try {
            if (scenario.equals("NO_AMBIENT")) assertThatCode(transaction::validateAmbient).doesNotThrowAnyException();
            else assertThatThrownBy(transaction::validateAmbient).isInstanceOf(IllegalStateException.class);
        } finally {
            if (TransactionSynchronizationManager.hasResource(source)) TransactionSynchronizationManager.unbindResource(source);
            TransactionSynchronizationManager.setActualTransactionActive(false);
            TransactionSynchronizationManager.setCurrentTransactionReadOnly(false);
            TransactionSynchronizationManager.setCurrentTransactionIsolationLevel(null);
        }
        verifyNoInteractions(source);
    }
}
