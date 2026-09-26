# kyc-compliance

**Architecture placeholder — no service code.**

Only caller of identity, document, AML, sanctions and PEP providers.

Owns its domain database. Other services must use its authorized API or events, never access its tables directly.

See [system architecture](../../docs/architecture/README.md).

Inconclusive checks and screening hits require authorized manual review; account restrictions remain until the required clearance is established. Account service owns restriction changes. The staff portal for manual compliance review is not assigned by the PNG and remains an open UI/access decision.
