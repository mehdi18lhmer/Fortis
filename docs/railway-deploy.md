# Deploying Fortis to Railway

Decision and reasons: [ADR 0019](adr/0019-railway-hosting.md). The phone app is built separately with EAS.

## Services

| Railway service | Config file (set as the service's "Config as code" path) | Public domain |
|---|---|---|
| `fortis-backend` | `backend/core/railway.json` | yes (`https://…up.railway.app`) |
| `fortis-ai` | `ai/service/railway.json` | **no** — private network only |

PostgreSQL is Neon (not a Railway service).

## Variables

`fortis-ai`:

| Variable | Value |
|---|---|
| `PORT` | `8001` |
| `FORTIS_AI_SERVICE_TOKEN` | a long random secret, the same as the backend's |
| `GROQ_API_KEY` | from console.groq.com |
| `SEARCH_PROVIDER` | `exa` |
| `EXA_API_KEY` | from exa.ai |

`fortis-backend`:

| Variable | Value |
|---|---|
| `FORTIS_DB_URL` | `jdbc:postgresql://<neon-host>/<database>?sslmode=require` |
| `FORTIS_DB_USER`, `FORTIS_DB_PASSWORD` | Neon role |
| `FORTIS_AI_URL` | `http://${{fortis-ai.RAILWAY_PRIVATE_DOMAIN}}:8001` |
| `FORTIS_AI_SERVICE_TOKEN` | same secret as `fortis-ai` |
| `FORTIS_OIDC_ISSUER`, `FORTIS_OIDC_AUDIENCE`, `FORTIS_OIDC_CLIENT_ID` | from `infra/auth0/setup-tenant.mjs` |
| `FORTIS_RECOMMENDATION_AGENT_ENABLED` | `true` to let the Recommendation Agent write the text |
| `FORTIS_TOKEN_ENCRYPTION_KEY` | only when Gmail/Outlook are enabled (ADR 0006) |

The app (EAS environment variables): `EXPO_PUBLIC_API_URL=https://<backend domain>` and the `EXPO_PUBLIC_OIDC_*` values.

## Check after a deploy

Before deploying a release that changes the database, identify the existing database's Flyway history and follow [the database upgrade instructions](../database/compatibility/README.md). Fresh and canonical V1–V18 databases can use normal application startup. The exact competing V1–V13 history must be backed up and explicitly converted during a maintenance window before the backend deploy. Unknown or partial histories require manual review; do not allow startup or `flyway repair` to guess.

```sh
curl -s https://<backend domain>/actuator/health      # {"status":"UP",...}
```

The backend log shows `Successfully applied N migrations` (first deploy) or `Schema ... is up to date`.

## Build the images locally

```sh
docker build -f backend/core/Dockerfile -t fortis-core .
docker build -f ai/service/Dockerfile -t fortis-ai .
```
