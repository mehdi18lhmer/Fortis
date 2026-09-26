# Fortis — website and app architecture

This folder now contains the **architecture structure only**, following `Document of archecture.png`. The new folders contain documentation, not application code.

## Existing website

Your website stays exactly where it was:

- `dist/index.html` — landing page
- `dist/assets/` — styles, scripts and photos
- `.openai/hosting.json` — existing hosting configuration

The website has not been moved, redesigned or migrated. Original supplied images and the architecture PNG are preserved.

## Planned organization

```text
apps/
  website/          Public website (reserved; existing files remain in dist)
  customer-web/     Customer web banking
  mobile/           Customer mobile banking
  admin/            Administration portal
  fraud-analyst/    Fraud review portal
  support/          Customer support portal
  operations/       Operations portal
services/           Banking, gateway, fraud and event-processing boundaries
packages/           Shared contracts, UI, tokens and technical utilities
infra/              Edge, data, events, storage, monitoring and deployment plans
docs/architecture/  System mapping, open decisions and future implementation order
tests/              Reserved verification structure
scripts/            Reserved future tooling
```

Start with [the architecture map](docs/architecture/README.md). It lists all backend domains and their responsibilities, following the supplied diagram.

**No new dependencies, application code, database setup, container configuration or cloud resources are included.**

The [diagram coverage map](docs/architecture/COVERAGE.md) shows how each major PNG block is represented. [Flows and ownership](docs/architecture/FLOWS.md) explains interactions, and [the review record](docs/architecture/REVIEW.md) records what has been checked.
