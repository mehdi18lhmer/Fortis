# ADR 0019 — Host the backend and the AI service on Railway, from Docker images

**Status:** Proposed (chosen by the project owner on 2026-12-08; built and tested locally, not yet deployed).

**Date:** 2026-12-08

## Context

- The Expo app needs a public `https://` backend before sign-up, log-in (Auth0, ADR 0014) and Google can work for anyone outside a developer's Mac. Expo/EAS builds and distributes the app; it does not run a Spring Boot server or a Python service.
- §2 and §5: one Spring Boot modular monolith (the only system of record) and **one** private Python service for the four agents (§3.4: not four deployed services). §19.3: Spring Boot owns all data; the AI service stores nothing.
- PostgreSQL already runs on Neon (`fortis` project, `production` branch).
- The repository had no deployable images: the backend ran with `./mvnw spring-boot:run`, the AI service with `uvicorn` on a laptop.
- The project owner chose Railway (simple Docker deploys, automatic HTTPS, private networking between services) and to stay on Groq's free plan for now.

## Decision

1. **Two Railway services from one repository**, each built from a Dockerfile with the repository root as build context:
   - `backend/core/Dockerfile` — multi-stage Maven build (Java 25), runs the jar as a non-root user on `$PORT`. The root context is needed because the pom copies `database/migrations` into the jar; Flyway applies them at start-up.
   - `ai/service/Dockerfile` — Python 3.15 slim with the `agents` and `api` extras, non-root, started by `python -m fortis_ai.api.serve`.
   - `backend/core/railway.json` and `ai/service/railway.json` select the Dockerfile and the health checks (`/actuator/health`, `/v1/health`).
2. **The AI service gets no public domain.** The backend calls it on Railway's private network (`FORTIS_AI_URL=http://<ai-service>.railway.internal:8001`) with `X-Fortis-Service-Token`, which already fails closed when unset.
3. **One dual-stack socket for the AI service** (`fortis_ai/api/serve.py`): `uvicorn --host ::` listens on IPv6 only (asyncio sets `IPV6_V6ONLY`). Railway's private network is IPv6, a Java client may try IPv4 first, so the launcher binds `::` with `IPV6_V6ONLY=0` and hands the socket to uvicorn.
4. **Configuration only through Railway variables**; `.dockerignore` keeps every `.env` out of the build context. The production profile is the default profile (no `dev`): no dev user, no `.env` import.
5. **Web search: Exa** (`SEARCH_PROVIDER=exa`, ADR 0005) on Railway, instead of hosting SearXNG as a third service.
6. **Groq stays on the free plan** (owner's choice): 200,000 tokens per day per model. When a model's daily quota is used up, the existing fallbacks apply (templates for recommendations, `WAITING`/retry for research, "I can't answer right now" in chat).

## Consequences

- One `git push` per service redeploys it; migrations run on the backend's start-up, as locally.
- The backend must start with Auth0 configured (`FORTIS_OIDC_*`) for real sign-in; without it the public API rejects every user call.
- Free Groq quotas are shared by all users: a few heavy users can exhaust a model for the day. Revisit with a paid Groq tier before a public launch.
- Region and data transfer (§20: CNDP, sending data to Groq) are still open; Railway's EU region is the default to stay close to Neon.
- Not covered here: EAS build profiles and store submission (PR #455), Gmail/Outlook OAuth redirect URIs (they must point at the Railway domain when enabled).

## Verified

- Both images build locally; the backend image started against an empty PostgreSQL 18, applied 19 migrations (now at v22) and answered `/actuator/health` with `UP`.
- The AI image answers `/v1/health` on both `[::1]` and `127.0.0.1`; `tests/test_serve.py` checks the dual-stack socket.
- Not yet verified: a deployment on Railway itself, and sign-in through Auth0 against it.
