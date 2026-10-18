package com.zhuoyu.delivery.datasteward.stagedupload;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.stereotype.Component;

class ResumableUploadPolicyRuntimeComponentTest {

    @Test
    void registersTheSharedUploadPolicyForTheRuntimeComponentScan() {
        ClassPathScanningCandidateComponentProvider scanner =
            new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Component.class));

        Set<String> components = scanner.findCandidateComponents(
                "com.zhuoyu.delivery.datasteward.stagedupload"
            ).stream()
            .map(definition -> definition.getBeanClassName())
            .collect(Collectors.toSet());

        assertThat(components).contains(ResumableUploadPolicy.class.getName());
    }
}
