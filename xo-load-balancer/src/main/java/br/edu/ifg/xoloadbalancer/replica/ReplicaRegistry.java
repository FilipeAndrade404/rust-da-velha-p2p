package br.edu.ifg.xoloadbalancer.replica;

import br.edu.ifg.xoloadbalancer.config.LoadBalancerProperties;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.net.InetAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * Mantém a lista de réplicas, checa a saúde delas periodicamente
 * e escolhe a próxima réplica por round-robin.
 */
@Component
public class ReplicaRegistry {

    private static final Logger log = LoggerFactory.getLogger(ReplicaRegistry.class);

    private final LoadBalancerProperties props;
    private final WebClient webClient;
    private final AtomicInteger cursor = new AtomicInteger();

    /** Mapa imutável substituído a cada descoberta (leitura sem lock). */
    private volatile Map<String, Replica> replicas = Map.of();
    private Disposable refreshTask;

    public ReplicaRegistry(LoadBalancerProperties props, WebClient webClient) {
        this.props = props;
        this.webClient = webClient;
    }

    @PostConstruct
    void start() {
        log.info("Descoberta de réplicas: {}", props.usesDnsDiscovery()
                ? "DNS " + props.serviceHost() + ":" + props.servicePort()
                : "lista fixa " + props.staticReplicas());

        refreshTask = Flux.interval(Duration.ZERO, props.refreshInterval())
                .concatMap(tick -> refresh().onErrorResume(e -> {
                    log.warn("Falha ao atualizar réplicas: {}", e.toString());
                    return Mono.empty();
                }))
                .subscribe();
    }

    @PreDestroy
    void stop() {
        if (refreshTask != null) refreshTask.dispose();
    }

    /** Descobre as réplicas e checa a saúde de todas, em paralelo. */
    public Mono<Void> refresh() {
        return discover()
                .doOnNext(this::updateReplicas)
                .thenMany(Flux.fromIterable(replicas.values()).flatMap(this::checkHealth))
                .then();
    }

    private Mono<List<String>> discover() {
        if (!props.usesDnsDiscovery()) {
            return Mono.just(props.staticReplicas());
        }
        // InetAddress é bloqueante: roda fora do event loop.
        return Mono.fromCallable(() -> Arrays.stream(InetAddress.getAllByName(props.serviceHost()))
                        .map(InetAddress::getHostAddress)
                        .sorted()
                        .map(ip -> "http://" + ip + ":" + props.servicePort())
                        .toList())
                .subscribeOn(Schedulers.boundedElastic());
    }

    private void updateReplicas(List<String> urls) {
        Map<String, Replica> current = replicas;
        Map<String, Replica> next = new LinkedHashMap<>();
        for (String url : urls) {
            next.put(url, current.getOrDefault(url, new Replica(url)));
        }
        Set<String> added = next.keySet().stream().filter(u -> !current.containsKey(u)).collect(Collectors.toSet());
        Set<String> removed = current.keySet().stream().filter(u -> !next.containsKey(u)).collect(Collectors.toSet());
        if (!added.isEmpty()) log.info("Réplicas adicionadas: {}", added);
        if (!removed.isEmpty()) log.info("Réplicas removidas: {}", removed);
        replicas = Map.copyOf(next);
    }

    /**
     * Considera viva qualquer réplica que responda HTTP (inclusive 404, enquanto
     * a API não tiver Actuator). 5xx, timeout ou erro de conexão = fora do ar.
     */
    private Mono<Void> checkHealth(Replica replica) {
        return webClient.get()
                .uri(replica.baseUrl() + props.healthPath())
                .exchangeToMono(resp -> resp.releaseBody().thenReturn(!resp.statusCode().is5xxServerError()))
                .timeout(props.healthTimeout())
                .onErrorReturn(false)
                .doOnNext(ok -> {
                    if (replica.markHealthy(ok)) {
                        log.info("Réplica {} agora está {}", replica.baseUrl(), ok ? "SAUDÁVEL" : "FORA DO AR");
                    }
                })
                .then();
    }

    /** Próxima réplica saudável (round-robin), ignorando as já tentadas. */
    public Optional<Replica> next(Set<String> exclude) {
        List<Replica> candidates = new ArrayList<>();
        for (Replica r : replicas.values()) {
            if (r.isHealthy() && !exclude.contains(r.baseUrl())) candidates.add(r);
        }
        if (candidates.isEmpty()) return Optional.empty();
        int i = Math.floorMod(cursor.getAndIncrement(), candidates.size());
        return Optional.of(candidates.get(i));
    }

    /** Chamado quando uma requisição real falha: tira a réplica do rodízio até o próximo health check. */
    public void reportFailure(Replica replica) {
        replica.recordFailure();
        if (replica.markHealthy(false)) {
            log.warn("Réplica {} retirada do rodízio após falha", replica.baseUrl());
        }
    }

    public List<Replica> all() {
        return List.copyOf(replicas.values());
    }
}
