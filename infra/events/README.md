# events

**Architecture requirements only — nothing deployed or configured.**

Kafka: three brokers, multiple availability zones, replication factor 3 and minimum ISR 2. Versioned schemas, transactional outbox, idempotent consumers, bounded retries and per-topic dead-letter queues.

Event producer, payload, version, ordering key, deduplication scope, compatibility rule, retention and replay permissions must be defined before implementation. Owner-local outboxes commit with domain facts. An event relay is not a cross-service database administrator.

See [event flow and unresolved contracts](../../docs/architecture/FLOWS.md).
