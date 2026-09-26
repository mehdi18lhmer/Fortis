# Fortis — website and app architecture

This folder now contains the **architecture structure only**, following `Document of archecture.png`. The architecture folders contain documentation. `apps/website` contains the existing static website; no new application code has been written.

## Existing website

The complete existing website is organized under `apps/website`:

- `apps/website/dist/index.html` — landing page
- `apps/website/dist/assets/` — styles, scripts and photos
- `apps/website/reference-images/` — original supplied website images
- `apps/website/README.md` — website documentation and preview instructions
- `.openai/hosting.json` — hosting configuration, now pointing to `apps/website/dist`

Only file locations have changed. Website content, design and functionality are preserved. The platform architecture PNG remains at the repository root.

## Planned organization

```text
apps/
  website/          Existing static website, assets and reference images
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
