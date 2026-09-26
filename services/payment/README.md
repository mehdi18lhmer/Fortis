# payment

**Architecture placeholder — no service code.**

Payment rails, clearing and settlement.

Owns its domain database. Other services must use its authorized API or events, never access its tables directly.

See [system architecture](../../docs/architecture/README.md).

Owns payment-rail adapters and clearing/settlement intake. Coordinate with card on authorization/hold references and with ledger on authorized postings; neither provider callbacks nor this service write ledger tables directly.

See [financial and card flows](../../docs/architecture/FLOWS.md).
