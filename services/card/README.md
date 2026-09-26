# card

**Architecture placeholder — no service code.**

Card lifecycle, controls and authorization.

Owns its domain database. Other services must use its authorized API or events, never access its tables directly.

See [system architecture](../../docs/architecture/README.md).

Owns the issuer/processor lifecycle relationship, card controls and manufacturing/shipping status. Payment owns clearing/settlement intake; ledger owns financial postings. Real-time authorization is distinct from settlement.

See [external integration ownership](../../docs/architecture/INTEGRATIONS.md).
