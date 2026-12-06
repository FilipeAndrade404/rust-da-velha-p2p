package br.edu.ifg.xoloadbalancer.replica;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Uma réplica da XO Assistant API e seu estado atual.
 */
public class Replica {

    private final String baseUrl;
    private final AtomicBoolean healthy = new AtomicBoolean(true);
    private final AtomicLong servedRequests = new AtomicLong();
    private final AtomicLong failures = new AtomicLong();
    private final AtomicReference<Instant> lastCheck = new AtomicReference<>();

    public Replica(String baseUrl) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    public String baseUrl() { return baseUrl; }
    public boolean isHealthy() { return healthy.get(); }
    public long servedRequests() { return servedRequests.get(); }
    public long failures() { return failures.get(); }
    public Instant lastCheck() { return lastCheck.get(); }

    /** @return true se o estado mudou (para logar só transições). */
    public boolean markHealthy(boolean value) {
        lastCheck.set(Instant.now());
        return healthy.getAndSet(value) != value;
    }

    public void recordSuccess() { servedRequests.incrementAndGet(); }
    public void recordFailure() { failures.incrementAndGet(); }
}
