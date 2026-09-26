# decision-history

**Architecture placeholder — no service code.**

Immutable, versioned risk decisions and override evidence.

Owns its domain database. Other services must use its authorized API or events, never access its tables directly.

See [system architecture](../../docs/architecture/README.md).

The record must preserve decision/transaction IDs, deterministic score, rules triggered, AI recommendation/confidence, evidence references, model/prompt/policy versions, human decision, override reason and final decision. Decision history and the WORM audit record have distinct responsibilities; neither is a mutable replacement for the other.
