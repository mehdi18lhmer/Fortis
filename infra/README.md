# Infrastructure

- `docker/docker-compose.yml`: local services for development. Start with `pnpm infra:up` (needs Docker and the repository-root `.env`).
  - `postgres` on `localhost:5432`
  - `searxng` on `127.0.0.1:8888`: private web search for the Research Agent (ADR 0005). Local only because SearXNG has no authentication.
- `searxng/settings.yml`: SearXNG config (JSON API on, bot limiter off). The secret key comes from `SEARXNG_SECRET` in `.env`.

Start only search: `docker compose --env-file .env -f infra/docker/docker-compose.yml up -d searxng`

See ARCHITECTURE.md §15 and ADR 0005.
