package br.edu.ifg.xoloadbalancer.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

/**
 * Propriedades "lb.*" do application.yaml.
 */
@ConfigurationProperties(prefix = "lb")
public record LoadBalancerProperties(
        String routePrefix,
        String serviceHost,
        int servicePort,
        List<String> staticReplicas,
        Duration refreshInterval,
        String healthPath,
        Duration healthTimeout,
        Duration requestTimeout,
        int maxRetries
) {

    public boolean usesDnsDiscovery() {
        return serviceHost != null && !serviceHost.isBlank();
    }
}
