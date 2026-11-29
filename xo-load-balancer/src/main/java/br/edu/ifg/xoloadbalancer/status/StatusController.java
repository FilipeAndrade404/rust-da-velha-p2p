package br.edu.ifg.xoloadbalancer.status;

import br.edu.ifg.xoloadbalancer.replica.ReplicaRegistry;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * GET /lb/replicas — mostra as réplicas conhecidas, se estão saudáveis
 * e quantas requisições cada uma atendeu. Útil para a apresentação.
 */
@RestController
public class StatusController {

    private final ReplicaRegistry registry;

    public StatusController(ReplicaRegistry registry) {
        this.registry = registry;
    }

    @GetMapping("/lb/replicas")
    public List<ReplicaStatus> replicas() {
        return registry.all().stream()
                .map(r -> new ReplicaStatus(r.baseUrl(), r.isHealthy(), r.servedRequests(), r.failures(), r.lastCheck()))
                .toList();
    }

    public record ReplicaStatus(String url, boolean healthy, long servedRequests, long failures, Instant lastCheck) {}
}
