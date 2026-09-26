# data

**Architecture requirements only — nothing deployed or configured.**

Database-per-service PostgreSQL; the ledger is authoritative. HA, PITR, encryption and restore testing are implementation requirements. Redis is non-authoritative.

The warehouse/lake is a separate analytical store fed asynchronously from events. Decision history and WORM audit remain distinct from the financial ledger. Retention, access, recovery objectives and backup restoration must be specified for each class of data; the diagram does not supply numerical RPO/RTO targets.
