# Sugestões para a integração (API e llamafile)

Nenhuma é obrigatória para o load balancer funcionar, mas melhoram a integração.

## XO Assistant API

### 1. Trocar `GET` por `POST` em `/next-move`
GET com corpo JSON é descartado por vários clientes e proxies.
```java
@PostMapping("/next-move")
public ResponseEntity<RecommendedMoveDTO> suggestNextMove(@RequestBody GameStateDTO gameStateDTO) { ... }
```

### 2. Adicionar o Actuator (health check)
`pom.xml`:
```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-actuator</artifactId>
</dependency>
```
`application.yaml`:
```yaml
management:
  endpoint:
    health:
      probes:
        enabled: true
```

### 3. Mais réplicas e probes em `k8s/xoassistant.yaml`
```yaml
spec:
  replicas: 3
  template:
    spec:
      containers:
        - name: xoassistant-api
          # ...
          readinessProbe:
            httpGet: { path: /actuator/health/readiness, port: 8080 }
            initialDelaySeconds: 10
            periodSeconds: 5
          livenessProbe:
            httpGet: { path: /actuator/health/liveness, port: 8080 }
            initialDelaySeconds: 20
            periodSeconds: 10
```
O cliente Rust deve chamar o **load balancer** (porta 30090), não a API direto.

## llamafile-runtime

### 4. Porta do container
O llamafile escuta na **8081** (Dockerfile e Service), mas o Deployment declara
`containerPort: 8080`. Funciona, porque o Service aponta para 8081, mas convém alinhar:
```yaml
ports:
  - containerPort: 8081
```
O README também manda rodar com `-p 8080:8080`; o correto seria `-p 8081:8081`.

### 5. Modelo
A proposta cita **Qwen3.5 0.8B-Q8_0**, mas o Dockerfile baixa o **Qwen3.5-4B-Q5_K_S**.
O 4B é bem mais lento em CPU, o que aumenta o tempo por jogada. Vale decidir qual usar
e ajustar o `LB_REQUEST_TIMEOUT` do load balancer.

### 6. Gargalo
Existe uma só réplica do llamafile. Todas as réplicas da API dividem o mesmo modelo,
então mais réplicas da API não aumentam a velocidade de inferência. Se a máquina
aguentar, `replicas: 2` no llamafile (o Service ClusterIP já distribui entre elas).
