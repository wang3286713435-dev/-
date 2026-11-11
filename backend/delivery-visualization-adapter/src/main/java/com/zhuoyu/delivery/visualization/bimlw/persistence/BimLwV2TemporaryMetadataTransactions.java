package com.zhuoyu.delivery.visualization.bimlw.persistence;

import javax.sql.DataSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

final class BimLwV2TemporaryMetadataTransactions {
    private final DataSource source;
    private final boolean compatibleManager;
    private final TransactionTemplate required;
    private final TransactionTemplate existing;

    BimLwV2TemporaryMetadataTransactions(NamedParameterJdbcTemplate jdbc, PlatformTransactionManager manager) {
        var classic = jdbc.getJdbcTemplate();
        source = classic == null ? null : classic.getDataSource();
        compatibleManager = source != null && manager instanceof DataSourceTransactionManager data
            && data.getDataSource() == source;
        required = new TransactionTemplate(manager);
        required.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        required.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        existing = new TransactionTemplate(manager);
        existing.setPropagationBehavior(TransactionDefinition.PROPAGATION_MANDATORY);
    }

    <T> T execute(TransactionCallback<T> work) {
        validateAmbient();
        return required.execute(status -> {
            validateAmbient();
            return work.doInTransaction(status);
        });
    }

    void validateAmbient() {
        if (!compatibleManager) throw new IllegalStateException("Temporary metadata requires the JDBC datasource transaction manager");
        if (TransactionSynchronizationManager.isActualTransactionActive()
            && (TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED).equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())
                || !TransactionSynchronizationManager.hasResource(source))) {
            throw new IllegalStateException("Temporary metadata requires a writable same-datasource READ_COMMITTED transaction");
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            // A different manager can incidentally bind a JDBC resource without owning its transaction.
            try { existing.execute(status -> null); }
            catch (org.springframework.transaction.IllegalTransactionStateException notOwned) {
                throw new IllegalStateException("Temporary metadata requires an existing datasource-owned transaction", notOwned);
            }
        }
    }
}
