package br.edu.ifg.xoloadbalancer.proxy;

import br.edu.ifg.xoloadbalancer.config.LoadBalancerProperties;
import br.edu.ifg.xoloadbalancer.replica.Replica;
import br.edu.ifg.xoloadbalancer.replica.ReplicaRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Recebe qualquer requisição em {lb.route-prefix}/** e repassa, sem bloquear,
 * para uma réplica da XO Assistant API escolhida por round-robin.
 * Se a réplica falhar (conexão, timeout ou 502/503/504), tenta a próxima.
 */
@RestController
public class ProxyController {

    private static final Logger log = LoggerFactory.getLogger(ProxyController.class);

    /** Headers que não devem ser repassados entre conexões (RFC 9110). */
    private static final Set<String> HOP_BY_HOP = Set.of(
            "connection", "keep-alive", "proxy-authenticate", "proxy-authorization",
            "te", "trailer", "transfer-encoding", "upgrade", "host", "content-length");

    public static final String SERVED_BY = "X-Served-By";

    private final ReplicaRegistry registry;
    private final WebClient webClient;
    private final LoadBalancerProperties props;

    public ProxyController(ReplicaRegistry registry, WebClient webClient, LoadBalancerProperties props) {
        this.registry = registry;
        this.webClient = webClient;
        this.props = props;
    }

    @RequestMapping("${lb.route-prefix}/**")
    public Mono<Void> proxy(ServerWebExchange exchange) {
        // O corpo é lido uma vez só, para poder ser reenviado em caso de retry.
        return DataBufferUtils.join(exchange.getRequest().getBody())
                .map(buf -> {
                    byte[] bytes = new byte[buf.readableByteCount()];
                    buf.read(bytes);
                    DataBufferUtils.release(buf);
                    return bytes;
                })
                .defaultIfEmpty(new byte[0])
                .flatMap(body -> attempt(exchange, body, new HashSet<>()));
    }

    private Mono<Void> attempt(ServerWebExchange exchange, byte[] body, Set<String> tried) {
        Replica replica = registry.next(tried).orElse(null);
        if (replica == null) {
            return writeError(exchange.getResponse(), HttpStatus.SERVICE_UNAVAILABLE,
                    tried.isEmpty() ? "Nenhuma réplica disponível" : "Todas as réplicas tentadas falharam");
        }
        tried.add(replica.baseUrl());

        ServerHttpRequest req = exchange.getRequest();
        String target = replica.baseUrl() + req.getURI().getRawPath()
                + (req.getURI().getRawQuery() != null ? "?" + req.getURI().getRawQuery() : "");

        WebClient.RequestBodySpec spec = webClient.method(req.getMethod())
                .uri(java.net.URI.create(target))
                .headers(h -> copyHeaders(req.getHeaders(), h));
        if (body.length > 0) spec.bodyValue(body);

        return spec.exchangeToMono(resp -> resp.bodyToMono(byte[].class)
                        .defaultIfEmpty(new byte[0])
                        .map(b -> new UpstreamResponse(resp.statusCode(), resp.headers().asHttpHeaders(), b)))
                .timeout(props.requestTimeout())
                .flatMap(up -> {
                    if (isReplicaFailure(up.status())) {
                        return Mono.error(new ReplicaFailure("HTTP " + up.status().value()));
                    }
                    replica.recordSuccess();
                    log.debug("{} {} -> {} ({})", req.getMethod(), req.getURI().getPath(), replica.baseUrl(), up.status());
                    return write(exchange.getResponse(), up, replica);
                })
                .onErrorResume(e -> {
                    // Timeout normalmente é o modelo (único, em CPU) demorando, não a réplica caída.
                    // Reenviar para outra réplica só aumentaria a fila no llamafile.
                    if (e instanceof java.util.concurrent.TimeoutException) {
                        log.warn("Timeout em {} após {}", replica.baseUrl(), props.requestTimeout());
                        return writeError(exchange.getResponse(), HttpStatus.GATEWAY_TIMEOUT,
                                "A réplica não respondeu em " + props.requestTimeout().toSeconds() + "s");
                    }
                    registry.reportFailure(replica);
                    if (tried.size() > props.maxRetries()) {
                        log.warn("Falha em {} e limite de tentativas atingido: {}", replica.baseUrl(), e.toString());
                        return writeError(exchange.getResponse(), HttpStatus.BAD_GATEWAY,
                                "Falha ao contatar as réplicas: " + e.getMessage());
                    }
                    log.warn("Falha em {} ({}), tentando outra réplica", replica.baseUrl(), e.toString());
                    return attempt(exchange, body, tried);
                });
    }

    private static boolean isReplicaFailure(HttpStatusCode status) {
        int s = status.value();
        return s == 502 || s == 503 || s == 504;
    }

    private static void copyHeaders(HttpHeaders from, HttpHeaders to) {
        from.forEach((name, values) -> {
            if (!HOP_BY_HOP.contains(name.toLowerCase(Locale.ROOT))) to.addAll(name, values);
        });
    }

    private Mono<Void> write(ServerHttpResponse response, UpstreamResponse up, Replica replica) {
        response.setStatusCode(up.status());
        copyHeaders(up.headers(), response.getHeaders());
        response.getHeaders().set(SERVED_BY, replica.baseUrl());
        return response.writeWith(Mono.just(response.bufferFactory().wrap(up.body())));
    }

    private Mono<Void> writeError(ServerHttpResponse response, HttpStatus status, String message) {
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        String json = "{\"status\":" + status.value() + ",\"error\":\"" + message.replace("\"", "'") + "\"}";
        return response.writeWith(Mono.just(response.bufferFactory().wrap(json.getBytes(StandardCharsets.UTF_8))));
    }

    private record UpstreamResponse(HttpStatusCode status, HttpHeaders headers, byte[] body) {}

    private static class ReplicaFailure extends RuntimeException {
        ReplicaFailure(String msg) { super(msg, null, false, false); }
    }
}
