# audit

**Architecture placeholder — no service code.**

Append-only audit ingestion and WORM export.

Owns its domain database. Other services must use its authorized API or events, never access its tables directly.

See [system architecture](../../docs/architecture/README.md).
