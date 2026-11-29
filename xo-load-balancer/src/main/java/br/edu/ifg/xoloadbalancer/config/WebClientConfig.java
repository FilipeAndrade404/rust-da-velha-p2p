package br.edu.ifg.xoloadbalancer.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.function.client.WebClient;

@Configuration
public class WebClientConfig {

    /** WebClient compartilhado (Reactor Netty, não bloqueante). */
    @Bean
    public WebClient webClient(WebClient.Builder builder) {
        return builder
                .codecs(c -> c.defaultCodecs().maxInMemorySize(2 * 1024 * 1024))
                .build();
    }
}
