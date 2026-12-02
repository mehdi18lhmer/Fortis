# Backend steps 1–4 — what was built, and your 4 TODOs

Branch: `feat/backend-postgres-auth-discovery`. Follows ARCHITECTURE.md §18 (steps 2–5 of the first vertical slice).

```
POST /v1/evidence/receipts ──► evidence + evidence_texts + outbox_events   (one transaction)
                                         │
              DiscoveryWorker (every 5 s)┘──► Python POST /v1/discovery/extract ──► Groq
                                         │
              ExtractionValidator (Java) ┘──► agent_runs + discovery_candidates (one transaction)
                                         │
GET  /v1/discoveries ◄───────────────────┘
POST /v1/discoveries/{id}/confirm ──► merchant + subscription (LIKELY) + links   (one transaction)
POST /v1/discoveries/{id}/reject
```

## What each step added

| Step | What | Main files |
|---|---|---|
| 1. PostgreSQL | JdbcClient + Flyway (applies `database/migrations` at startup). Receipts are saved in `evidence` and `evidence_texts`, the raw text is deleted after 90 days, and the idempotency key is unique **per user** | `ingestion/JdbcReceiptRepository`, `pom.xml`, `application*.properties` |
| 2. Login | Spring Security, HTTP Basic, one dev fixture user. The user id comes only from `CurrentUser`, never from the request | `common/security/*` |
| 3. Discovery | Transactional outbox → worker → private Python API → Groq. Java re-checks every field: its quote must be in the receipt and its value must be well-formed | `common/outbox/*`, `discovery/*`, `ai/service/fortis_ai/agents/discovery.py`, `ai/service/fortis_ai/api/app.py` |
| 4. Review | List, confirm (with corrections) and reject. Confirm creates or updates ONE subscription per merchant | `discovery/DiscoveryReviewService`, `discovery/DiscoveryController`, `merchants/*`, `subscriptions/*` |

## Your 4 TODOs (do them in this order)

Each one is a method that throws `UnsupportedOperationException("TODO …")`. Its comment has a step-by-step plan, and one test class tells you when it's right.

| # | Method | Test | Why this order |
|---|---|---|---|
| 1 | `common/security/CurrentUser.id()` | `./mvnw test -Dtest=CurrentUserTest` | Short. Every HTTP test needs it. |
| 2 | `ingestion/JdbcReceiptRepository.saveIfAbsent()` | `./mvnw test -Dtest=JdbcReceiptRepositoryTest` | Your first SQL: `INSERT … ON CONFLICT DO NOTHING`. |
| 3 | `discovery/ExtractionValidator.validate()` | `./mvnw test -Dtest=ExtractionValidatorTest` | Pure Java logic, no database. |
| 4 | `discovery/DiscoveryReviewService.confirm()` | `./mvnw test -Dtest=DiscoveryReviewIntegrationTest` | Ties it all together in one `@Transactional`. |

**Update (Step A):** the plan for TODO 4 gained two lines. It now calls `SubscriptionFields.from(merged, corrections.renewalDate() != null)` and `requestAnalysis(userId, c.id())`. See its comment. The next step continues in `STEP_A.md`, which has 2 more TODOs. With all 6 done, `./mvnw test` must show **114 tests, 0 failures**.

## Running the tests (Docker via Colima)

The integration tests start a throw-away PostgreSQL 17 with Testcontainers. Colima's Docker socket is not at the default path, so set this once per terminal (or put it in `~/.zshrc`):

```sh
export DOCKER_HOST=unix://$HOME/.colima/default/docker.sock
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
cd backend/core && ./mvnw test
```

## Running everything locally (3 terminals)

Add to the repository-root `.env` (see `.env.example`): `FORTIS_DEV_PASSWORD` (12+ characters), `FORTIS_AI_SERVICE_TOKEN` (`openssl rand -hex 32`), and `FORTIS_DB_PORT=5434`. Port 5434 is needed because your Homebrew PostgreSQL 16 already uses 5432.

```sh
# 1. database (Flyway in the backend creates the schema; Docker no longer does)
SEARXNG_SECRET=unused docker compose --env-file .env -f infra/docker/docker-compose.yml up -d postgres
#    (or set SEARXNG_SECRET in .env and use `pnpm infra:up`)

# 2. private AI service
cd ai/service && .venv/bin/uvicorn fortis_ai.api.app:create_app --factory --host 127.0.0.1 --port 8001

# 3. backend, dev profile (reads ../../.env)
cd backend/core && ./mvnw spring-boot:run -Dspring-boot.run.profiles=dev

# try it (synthetic receipt), user = 00000000-0000-4000-8000-00000000d0e5
curl -u "00000000-0000-4000-8000-00000000d0e5:$FORTIS_DEV_PASSWORD" -H 'Content-Type: application/json' \
  -d '{"idempotencyKey":"demo-0001","text":"Synthetic receipt - Canva Pro, 110.00 MAD per month"}' \
  http://127.0.0.1:8080/v1/evidence/receipts
curl -u "…same…" http://127.0.0.1:8080/v1/discoveries          # after ~5 s
curl -u "…same…" -X POST http://127.0.0.1:8080/v1/discoveries/<id>/confirm \
  -H 'Content-Type: application/json' -d '{"merchant":"Canva"}'
```

## Decisions and known limits (temporary defaults, ARCHITECTURE.md §20)

- **HTTP Basic + one fixture user** is the §18 "auth fixture", not the final login. Real identity (OIDC/JWT) replaces `SecurityConfig`/`DevUserConfig` later; nothing else changes.
- **A subscription created from a confirmed receipt is `LIKELY`**, not `CONFIRMED_BILLING`, because a receipt alone is a billing claim (§6, §19.7).
- **Raw receipt text retention: 90 days** (`fortis.evidence.text-retention`). Nothing deletes it on schedule yet.
- **Unknown merchants are created in the shared `merchants` table** from the name the user confirmed. Later this should be curated.
- **Reconcile is "one active subscription per merchant".** An older receipt confirmed later can overwrite newer values; comparing evidence dates is future work.
- **Service-to-service auth is a shared token header.** A real deployment also needs a private network and mTLS (§11.2).
- **Not done yet (§18 steps 8+):** value assessment, `GET /v1/subscriptions`, the Expo card, Docker images for the backend and AI service.
