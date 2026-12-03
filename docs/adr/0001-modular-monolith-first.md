# ADR 0001 — Modular monolith first, microservices later

**Status:** proposed under the archived neobank architecture; partly superseded by [ADR 0002](0002-subscription-intelligence-pivot.md) — the monolith is now Spring Boot (ARCHITECTURE.md §5, §19 rule 14).

## Context
The target architecture is microservices + Kafka + Kubernetes. Building all of that for a prototype is slow.

## Decision
Each core service and AI component is its own workspace package (`backend/services/*`, `ai/*`) with a clear boundary.
`backend/api` composes them in one process. Events go through the `EventBus` interface (in-memory now, Kafka later).

## Consequences
- Fast to build and run locally.
- Any service can later be moved into its own deployable without changing its code's boundaries.
