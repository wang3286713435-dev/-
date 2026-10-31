package com.zhuoyu.delivery.datasteward.maintenance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class FileWorkTransactionHandoffTest {
    @Test
    void aSuccessfulCommitKeepsTheStreamReadableUntilTheCallerClosesIt() throws Exception {
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var closes = new AtomicInteger();
        var transactions = new DataSourceTransactionManager(
            new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID(), "sa", ""));
        var factory = new ProxyFactory(new Source(gate, closes));
        factory.addAdvice(new TransactionInterceptor(transactions, new AnnotationTransactionAttributeSource()));
        var stream = ((Source) factory.getProxy()).open();
        try {
            assertThat(closes.get()).isZero();
            assertThat(gate.drain().mode()).isEqualTo(FileWorkGate.Mode.DRAINING);
            assertThat(stream.read()).isEqualTo(1);
        } finally { stream.close(); }
        assertThat(closes.get()).isEqualTo(1);
        assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
    }

    @Test
    void aJoinedRollbackOnlyTransactionClosesTheStreamBeforeUnexpectedRollbackReachesTheCaller() {
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var closes = new AtomicInteger();
        var transactions = new DataSourceTransactionManager(
            new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID(), "sa", ""));
        var target = new Source(gate, closes);
        target.beforeOpen = () -> new TransactionTemplate(transactions)
            .executeWithoutResult(status -> status.setRollbackOnly());
        var factory = new ProxyFactory(target);
        factory.addAdvice(new TransactionInterceptor(transactions, new AnnotationTransactionAttributeSource()));
        var source = (Source) factory.getProxy();

        assertThatThrownBy(source::open).isInstanceOf(org.springframework.transaction.UnexpectedRollbackException.class);
        assertThat(closes.get()).isEqualTo(1);
        assertThat(gate.snapshot().activeWork()).isZero();
        assertThat(gate.drain().mode()).isEqualTo(FileWorkGate.Mode.QUIESCENT);
    }

    @Test
    void aRealTransactionProxyCommitFailureClosesTheResourceBeforeItReachesTheCaller() {
        var gate = new FileWorkGate(FileWorkGate.Mode.OPEN);
        var closes = new AtomicInteger();
        var dataSource = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "");
        var transactions = new DataSourceTransactionManager(dataSource) {
            @Override protected void doCommit(DefaultTransactionStatus status) {
                throw new TransactionSystemException("isolated commit failure");
            }
        };
        var factory = new ProxyFactory(new Source(gate, closes));
        factory.addAdvice(new TransactionInterceptor(transactions, new AnnotationTransactionAttributeSource()));
        var source = (Source) factory.getProxy();

        assertThatThrownBy(source::open).isInstanceOf(TransactionSystemException.class);
        assertThat(closes.get()).isEqualTo(1);
        assertThat(gate.snapshot().activeWork()).isZero();
        assertThat(gate.snapshot().mode()).isEqualTo(FileWorkGate.Mode.RECOVERY_REQUIRED);
    }

    public static class Source {
        private final FileWorkGate gate;
        private final AtomicInteger closes;
        Runnable beforeOpen = () -> { };
        Source(FileWorkGate gate, AtomicInteger closes) { this.gate = gate; this.closes = closes; }
        @Transactional
        public InputStream open() throws Exception {
            beforeOpen.run();
            return gate.openStream(() -> new ByteArrayInputStream(new byte[]{1}) {
                @Override public void close() { closes.incrementAndGet(); }
            });
        }
    }
}
