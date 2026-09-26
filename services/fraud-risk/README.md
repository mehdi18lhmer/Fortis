# fraud-risk

**Architecture placeholder — no service code.**

Deterministic risk policy, validators and human review.

Owns its domain database. Other services must use its authorized API or events, never access its tables directly.

See [system architecture](../../docs/architecture/README.md).

The internal pipeline must account for feature extraction, deterministic rules, behavioral risk, scoring, strict AI/evidence validation, versioned policy decisions, human review and fallback. These are logical modules inside this boundary, not additional services mandated by the diagram.

See [fraud and review flow](../../docs/architecture/FLOWS.md).
