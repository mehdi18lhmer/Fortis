# transaction

**Architecture placeholder — no service code.**

Idempotent transaction orchestration and outbox.

Owns its domain database. Other services must use its authorized API or events, never access its tables directly.

See [system architecture](../../docs/architecture/README.md).
