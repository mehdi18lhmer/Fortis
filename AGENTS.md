# Fortis

## Current scope
Architecture and folder organization only. Do not implement applications, services, dependencies, infrastructure configuration or design changes until the user explicitly asks for implementation.

The reference is `Document of archecture.png`. Read `docs/architecture/README.md` for the folder mapping and boundaries.

Existing website files live in `apps/website/dist/`. Original supplied website images live in `apps/website/reference-images/`. Preserve their contents. `.openai/hosting.json` points to `apps/website/dist`.

## Browsing
Use `/browse` from gstack for web browsing. Never use `mcp__claude-in-chrome__*` tools.
