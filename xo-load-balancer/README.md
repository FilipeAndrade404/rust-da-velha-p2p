# XO Load Balancer (Spring WebFlux)

Load balancer reativo do Jogo da Velha Distribuído. Recebe as requisições do
cliente Rust e distribui entre as réplicas da **XO Assistant API** no Kubernetes.

```
Cliente Rust ──► XO Load Balancer (:30090) ──round-robin──► XO Assistant API (réplicas)
                                                                  └──► llamafile / Qwen3.5 (:8081)
```

## O que ele faz

- **Proxy não bloqueante**: tudo em `/api/**` é repassado para uma réplica
  (`/api/assistant/next-move` → `http://<réplica>:8080/api/assistant/next-move`).
  Método, headers, query e corpo são mantidos, então mudanças na API não exigem
  mudanças aqui.
- **Round-robin** entre as réplicas saudáveis.
- **Descoberta de réplicas**:
  - Kubernetes: DNS de um Service *headless* (`LB_SERVICE_HOST`), que devolve o IP de cada pod.
  - Local: lista fixa (`LB_STATIC_REPLICAS=http://localhost:8080,http://localhost:8081`).
- **Health check** periódico (a cada 5s): réplicas fora do ar saem do rodízio e voltam sozinhas.
- **Recuperação após falha**: se a réplica recusa conexão ou devolve 502/503/504,
  ela sai do rodízio e a requisição é **reenviada para outra réplica** (até `lb.max-retries`).
  Timeout **não** é reenviado: todas as réplicas usam o mesmo modelo, então reenviar só aumentaria a fila.
- Header **`X-Served-By`** em toda resposta, indicando qual réplica atendeu.
- **`GET /lb/replicas`**: estado de cada réplica (saudável, requisições atendidas, falhas).

## Configuração (variáveis de ambiente)

| Variável | Padrão | Descrição |
|---|---|---|
| `LB_SERVICE_HOST` | vazio | DNS do Service headless. Se vazio, usa a lista fixa. |
| `LB_SERVICE_PORT` | `8080` | Porta das réplicas. |
| `LB_STATIC_REPLICAS` | `http://localhost:8080` | Réplicas para rodar local. |
| `LB_HEALTH_PATH` | `/actuator/health` | Endpoint de saúde das réplicas. |
| `LB_REQUEST_TIMEOUT` | `60s` | Tempo máximo por requisição (modelo em CPU é lento). |

Enquanto a API não tiver Actuator, qualquer resposta HTTP (inclusive 404) conta
como "viva"; só erro de conexão, timeout ou 5xx marca a réplica como fora do ar.

## Rodando local

```bash
# suba 2 instâncias da API (ex.: portas 8080 e 8082) e depois:
LB_STATIC_REPLICAS=http://localhost:8080,http://localhost:8082 ./mvnw spring-boot:run

curl -i -X GET http://localhost:8090/api/assistant/next-move \
  -H "Content-Type: application/json" \
  -d '{"board":[["X",null,null],[null,"O",null],[null,null,null]],"player":"X"}'

curl http://localhost:8090/lb/replicas
```
(Evite a porta 8081 localmente: é a do llamafile.)

## Testes

```bash
./mvnw test
```
O teste sobe duas réplicas falsas e uma porta morta, e verifica o round-robin
e o desvio da réplica fora do ar.

## Kubernetes

```bash
docker build -t xo-load-balancer:v1 .      # o Dockerfile já compila
kubectl apply -f k8s/xo-load-balancer.yaml
kubectl scale deployment xoassistant-api --replicas=3
```
O cliente Rust passa a chamar `http://<ip-do-nó>:30090/api/assistant/next-move`.

Para demonstrar a recuperação após falha: `kubectl delete pod <um-pod-da-api>` durante
o jogo e acompanhar `/lb/replicas` e os logs do load balancer.

Pontos de integração com a API e o llamafile: [`docs/SUGESTOES-API.md`](docs/SUGESTOES-API.md).
