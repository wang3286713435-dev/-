package com.zhuoyu.delivery.datasteward.nas.metadata;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.annotation.PersistenceExceptionTranslationPostProcessor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class ProjectMetadataIntentSpringWiringTest {
    @Test
    void repositoryCanBeProxiedByTheRealSpringExceptionTranslationInfrastructure() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(PersistenceExceptionTranslationPostProcessor.class, () -> {
                var translation = new PersistenceExceptionTranslationPostProcessor();
                translation.setProxyTargetClass(true);
                return translation;
            });
            context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
            context.registerBean(NamedParameterJdbcTemplate.class, () -> new NamedParameterJdbcTemplate(
                new DriverManagerDataSource("jdbc:h2:mem:metadata_proxy", "sa", "")));
            context.register(ProjectMetadataIntentRepository.class);
            context.refresh();
            var repository = context.getBean(ProjectMetadataIntentRepository.class);
            assertThat(AopUtils.isCglibProxy(repository)).isTrue();
            assertThat(repository.normalize("隔离项目", null).projectName()).isEqualTo("隔离项目");
        }
    }
}
