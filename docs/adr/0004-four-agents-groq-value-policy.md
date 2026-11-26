# ADR 0004 — Four Groq agent roles and a deterministic value policy; remove the MLP

**Status:** Accepted by the project owner on 2026-11-26. Source: the team proposal `Fortis_AI_Architecture_and_Database_Design.pdf` (2026-11-25). The team-meeting decisions listed in that document are tracked in `ARCHITECTURE.md` §20.

**Date:** 2026-11-26

## Context

- `ARCHITECTURE.md` (edition 2026-11-14) specified **two** LLM agents (Discovery, Recommendation) plus a supervised **MLP** classifier (7→16→8→3, TensorFlow/Keras) for HIGH/MODERATE/LOW value labels, with Financial/Usage/Monitoring analyzers in Spring Boot.
- The analyzers and coordinator were built in Python instead (PR #398, [ADR 0003](0003-python-deterministic-analyzers.md)).
- There is no approved labeled dataset to train or evaluate an MLP, and a dashboard label must be reproducible and testable.
- Users also need sourced plan prices/taxes and a way to ask questions about their subscriptions.

## Decision

1. **Remove the custom neural network.** The HIGH / MODERATE / LOW / INSUFFICIENT_EVIDENCE label comes from a **versioned, deterministic Python Value Assessment Policy** that combines Financial outputs, Usage outputs with coverage, and a per-subscription user questionnaire. An LLM may flag a case for review but can never change the stored label.
2. **Four LLM agent roles**, all inside the one private Python service and sharing one Groq client with per-role tool permissions:
   - **Discovery** — billing email → candidate subscription (user confirms).
   - **Research** — official prices/tax terms and permitted community context → sourced, dated findings. Model memory is never evidence.
   - **Recommendation** — proposes KEEP / REVIEW / DOWNGRADE / COMPARE_ALTERNATIVE / CONSIDER_CANCELLATION; deterministic validators reject unsupported claims.
   - **Chatbot** — answers questions using a small allowlist of read-only, user-scoped tools; repeats the stored assessment instead of creating a new one.
3. **LLM provider: Groq.** `openai/gpt-oss-120b` for Discovery, Research and Recommendation; `openai/gpt-oss-20b` for the Chatbot initially. Model IDs are environment configuration, verified against live provider docs and quotas before deployment.
4. **The deterministic analyzers stay in Python** (accepts [ADR 0003](0003-python-deterministic-analyzers.md)). Spring Boot owns identity, consent, OAuth, persistence, workflows and delivery; the Python service never connects to the production database.
5. **Private Python endpoints** become `POST /v1/analysis/run`, `/v1/discovery/extract`, `/v1/value/assess`, `/v1/research/lookup`, `/v1/recommendations/generate`, `/v1/chat/respond` (replacing `/internal/extract`, `/internal/classify`, `/internal/recommend`).
6. **Database:** add `email_scan_runs`, `email_message_refs`, `subscription_charges`, `service_identity_map`, `discovery_candidates`, `questionnaire_responses`, `analysis_runs`, `analysis_results`, `value_assessments`, `research_findings` (replaces `service_prices`), `chat_sessions`/`chat_messages`, `reminders`; drop `subscription_features` and `classification_predictions`. See `ARCHITECTURE.md` §6.

## Consequences

- No model training pipeline, notebooks or TensorFlow dependency in V1.
- The value rubric (weights/thresholds) and questionnaire fields must be approved before labels are shown to users.
- User data is sent to an external LLM provider: minimize and redact it, record provider/model per call, and confirm CNDP / international-transfer obligations before real users.
- Open PR #400 (database setup) must be reconciled with the new §6 tables before merge or in a follow-up migration.
- A learned model can be reconsidered only with real, consented, labeled data that measurably beats the policy, through a new ADR.
