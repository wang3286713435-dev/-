package com.zhuoyu.delivery.core.auth.application;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zhuoyu.delivery.core.auth.repository.JdbcUnifiedSessionRevocationRepository;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

@SpringJUnitConfig(UnifiedSessionRevocationTransactionBoundaryTest.Config.class)
class UnifiedSessionRevocationTransactionBoundaryTest {

    @jakarta.annotation.Resource
    private UnifiedSessionRevocationService service;

    @jakarta.annotation.Resource
    private PlatformTransactionManager transactionManager;

    @Test
    void authorizationLockRequiresAndReusesTheCallersTransaction() {
        assertThatThrownBy(() -> service.lockAuthorizationChange(9L))
            .isInstanceOf(IllegalTransactionStateException.class);

        assertThatCode(() -> new TransactionTemplate(transactionManager).executeWithoutResult(
            ignored -> service.lockAuthorizationChange(9L)
        )).doesNotThrowAnyException();
    }

    @Configuration
    @EnableTransactionManagement
    static class Config {

        @Bean
        JdbcUnifiedSessionRevocationRepository repository() {
            JdbcUnifiedSessionRevocationRepository repository =
                mock(JdbcUnifiedSessionRevocationRepository.class);
            when(repository.lockUserForAuthorizationChange(9L)).thenReturn(true);
            return repository;
        }

        @Bean
        UnifiedSessionRevocationService service(
            JdbcUnifiedSessionRevocationRepository repository
        ) {
            return new UnifiedSessionRevocationService(repository);
        }

        @Bean
        PlatformTransactionManager transactionManager() {
            return new ThreadBoundTransactionManager();
        }
    }

    private static final class ThreadBoundTransactionManager
        extends AbstractPlatformTransactionManager {

        private final ThreadLocal<TransactionState> state =
            ThreadLocal.withInitial(TransactionState::new);

        @Override
        protected Object doGetTransaction() {
            return state.get();
        }

        @Override
        protected boolean isExistingTransaction(Object transaction) {
            return ((TransactionState) transaction).active;
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            ((TransactionState) transaction).active = true;
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }

        @Override
        protected void doCleanupAfterCompletion(Object transaction) {
            state.remove();
        }
    }

    private static final class TransactionState {
        private boolean active;
    }
}
