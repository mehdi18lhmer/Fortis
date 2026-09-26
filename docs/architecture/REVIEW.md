# Architecture review — 26 September 2026

## Conclusion

The repository is organized appropriately as an **architecture-only blueprint** of the supplied PNG. All seven application entrypoints and the major banking, risk, event, data, external-integration and operational boundaries are represented. New folders contain documentation only.

This is a structure/documentation review, not a validation of running banking software. The architecture still needs the decisions listed in [DECISIONS.md](DECISIONS.md) before implementation can be specified reliably.

## Findings addressed

| Finding | Documentation correction |
| --- | --- |
| No explicit trace from PNG blocks to folders | Added [coverage map](COVERAGE.md), including manufacturing/shipping, manual compliance review, analytical storage and operational requirements |
| Fraud pipeline and decision records were described too briefly | Added pipeline stages, validator/fallback boundaries, human-action ownership and required decision-history fields |
| Card and payment responsibilities could overlap | Clarified lifecycle/authorization versus clearing/settlement; ledger remains sole posting authority |
| Cross-database completion and event meaning were under-specified | Distinguished ledger-local commits/outbox from transaction-workflow commits; producer and meaning of completion events remain an explicit decision |
| Gateway description still referred to removed implementation behavior | Replaced it with the intended API responsibility and domain-level authorization boundary |
| Future work sequence could imply audit/observability came too late | Moved baseline audit/tracing/access requirements before the first financial slice |
| Diagram details did not resolve all access/provider choices | Recorded manual compliance portal placement, vendor/protocol choices and contract/recovery questions as open |

## Review checks

- Application directory inventory: seven documented entrypoints.
- Backend directory inventory: eighteen documented logical boundaries; deployment count is undecided.
- Diagram coverage: all major blocks have an explicit documentation mapping.
- New project areas: Markdown documents only; no application code, installed dependencies, secrets or executable infrastructure configuration.
- Internal document links: checked against actual local paths.
- Existing website, hosting configuration, supplied images and PNG: compared with the preservation baseline captured at the start of this review.

No build, runtime, database or security-control tests apply to this documentation-only setup. No software was implemented, moved or deployed during the review.

## Still open

The decisions document remains authoritative for unresolved implementation choices. In particular, transactional recovery/reservation semantics, permission assignments, provider contracts and production recovery/SLO requirements must be resolved and later tested. Folder completeness must not be mistaken for a production-ready design.

## Subsequent website organization

Following the user’s request, the existing website was moved from root `dist/` to `apps/website/dist/`; the supplied website images moved to `apps/website/reference-images/`. Hosting and documentation paths were updated. The documentation-only checks above describe the architecture review before this relocation: the website folder now intentionally contains existing code, while the other architecture areas remain documentation-only. No website implementation or design was changed.
