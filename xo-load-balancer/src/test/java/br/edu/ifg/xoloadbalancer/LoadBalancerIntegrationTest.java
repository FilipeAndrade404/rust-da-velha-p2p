package br.edu.ifg.xoloadbalancer;

import br.edu.ifg.xoloadbalancer.replica.ReplicaRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Sobe duas "réplicas" falsas da XO Assistant API e uma porta morta,
 * e verifica round-robin + retry para outra réplica.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class LoadBalancerIntegrationTest {

    static DisposableServer replicaA = fakeReplica("A");
    static DisposableServer replicaB = fakeReplica("B");
    static final int DEAD_PORT = 1; // nada escuta aqui

    @Value("${local.server.port}") int port;
    @Autowired ReplicaRegistry registry;

    static DisposableServer fakeReplica(String name) {
        return HttpServer.create().port(0)
                .route(r -> r.route(req -> req.uri().startsWith("/api/"),
                        (req, res) -> req.receive().aggregate().asString().defaultIfEmpty("")
                                .flatMap(body -> res.header("Content-Type", "application/json")
                                        .sendString(Mono.just("{\"replica\":\"" + name + "\",\"echo\":" +
                                                (body.isEmpty() ? "null" : body) + "}")).then())))
                .bindNow();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("lb.static-replicas", () -> "http://localhost:" + replicaA.port()
                + ",http://localhost:" + replicaB.port() + ",http://localhost:" + DEAD_PORT);
        r.add("lb.refresh-interval", () -> "1h");
    }

    @AfterAll
    static void tearDown() {
        replicaA.disposeNow();
        replicaB.disposeNow();
    }

    @BeforeEach
    void refresh() {
        registry.refresh().block();
    }

    @Test
    void distribuiEntreReplicasSaudaveisEIgnoraAMorta() {
        WebClient client = WebClient.create("http://localhost:" + port);
        List<String> servedBy = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            String body = client.post().uri("/api/assistant/next-move")
                    .header("Content-Type", "application/json")
                    .bodyValue("{\"board\":[[\"X\",null,null],[null,\"O\",null],[null,null,null]],\"player\":\"X\"}")
                    .retrieve().bodyToMono(String.class).block();
            assertThat(body).contains("\"player\":\"X\"");
            servedBy.add(body.contains("\"replica\":\"A\"") ? "A" : "B");
        }
        assertThat(servedBy).contains("A", "B");
        assertThat(registry.all()).filteredOn(r -> r.baseUrl().endsWith(":" + DEAD_PORT))
                .allMatch(r -> !r.isHealthy());
    }

    @Test
    void endpointDeStatusListaAsReplicas() {
        String json = WebClient.create("http://localhost:" + port).get().uri("/lb/replicas")
                .retrieve().bodyToMono(String.class).block();
        assertThat(json).contains(String.valueOf(replicaA.port()), String.valueOf(replicaB.port()));
    }
}
