# ADR 0001 — Modular monolith first, microservices later

**Status:** proposed (ARCHITECTURE.md §14 item 2)

## Context
The target architecture is microservices + Kafka + Kubernetes. Building all of that for a prototype is slow.

## Decision
Each core service and AI component is its own workspace package (`services/*`, `ai/*`) with a clear boundary.
`apps/api` composes them in one process. Events go through the `EventBus` interface (in-memory now, Kafka later).

## Consequences
- Fast to build and run locally.
- Any service can later be moved into its own deployable without changing its code's boundaries.
