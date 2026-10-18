package com.zhuoyu.delivery.collaboration.config;

import com.zhuoyu.delivery.collaboration.identity.ProviderSubjectHasher;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class CollaborationConfiguration {

    @Bean
    public Clock collaborationClock() {
        return Clock.systemUTC();
    }

    @Bean
    public ProviderSubjectHasher providerSubjectHasher(CollaborationIdentityProperties identityProperties) {
        return new ProviderSubjectHasher(identityProperties.getSubjectPepper());
    }
}
