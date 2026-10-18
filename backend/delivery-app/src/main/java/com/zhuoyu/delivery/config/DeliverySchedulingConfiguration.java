package com.zhuoyu.delivery.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Keeps all scheduled business work out of the dedicated remote gateway JVM. */
@Configuration(proxyBeanMethods = false)
@Profile("!bim-worker-gateway")
@EnableScheduling
public class DeliverySchedulingConfiguration {
}
