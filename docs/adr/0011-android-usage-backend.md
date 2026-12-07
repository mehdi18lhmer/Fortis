# ADR 0011: Selected Android app usage intake

Status: Implemented backend; native Android collection is a separate client integration.

Fortis records only daily foreground-activity summaries for apps explicitly selected by the user and linked to their own subscriptions. These observations do not establish payment, intrinsic value, or activity on other devices. Existing Python Usage Analyzer calculations remain authoritative. Revoked sources older than 32 days are excluded from the 30-day summary request, while their stored history remains exportable. No value-policy approval or automatic cancellation is introduced.

## Public API

All endpoints require the user's normal authenticated session. User IDs and merchant IDs are resolved by the backend.

- `POST /v1/devices/register`: 201, body below. Requires active `ANDROID_USAGE` / `USAGE_MONITORING` consent; if consent contains an `apps` list, every selected service must appear in it. The pilot admits at most 20 usage connections that are active or were revoked in the last 32 days. Revocation does not immediately release a recent-history slot; registration returns 409 until a slot is available. This keeps the account summary within its 2,000 selected-source and 60,000 daily-row limits. Platform is `ANDROID`; timezone is an IANA identifier. Accepted timezones are the intersection of Java zone names and the Python analyzer’s pinned IANA zone format/database (`resources/usage/time-zones.txt`, checked by Python tests); Java-only and bare aliases are rejected. Start date is within the last 90 days. Each app can appear once per device; multiple selected apps may share an owned subscription (forward migration V16).
- `GET /v1/devices`: `{devices:[{id,platform,timeZone,monitoringStartedOn,lastSeenAt,revokedAt}]}`; no credential or hash.
- `DELETE /v1/devices/{id}`: 204, idempotent. Another user's device returns 404. Stops uploads; preserves historical summaries until account deletion.
- `POST /v1/usage/daily`: requires `X-Fortis-Device-Token` in addition to login. Accepts up to 1,000 events atomically; returns `{accepted,duplicates}`. A bad or revoked device token returns HTTP 401. Missing consent returns HTTP 403. Invalid dates or unselected apps return HTTP 400. Changed events or conflicting app/day data return HTTP 409. Exact retries are ignored. Event IDs are unique per user. Only completed days within the device monitoring period and last 90 days are accepted. Seconds must be JSON integer tokens 0–86400 (fractions, strings and booleans are rejected); null is rejected, never converted to zero. Source is set server-side to `ANDROID_USAGE_STATS`.
- `GET /v1/subscriptions/{id}/usage`: last 30 completed days in the user's timezone; another user's subscription returns 404. Returns `{subscriptionId,start,end,timeZone,monitoringEnabled,selections,coverage,services,note}`. `selections` maps each service ID to its owned subscription. Analyzer dependency failures and malformed, incomplete, inconsistent or out-of-scope responses return HTTP 503. The HTTP client validates requested service/device scope, coverage counters and cross-device bounds before publishing a report. `monitoringEnabled` describes current consent/device state; nested coverage describes the historical window. No selected source gives `NONE_CONNECTED`, an empty services list, and no AI request.

Registration example:

```json
{
  "platform": "ANDROID",
  "timeZone": "Africa/Casablanca",
  "monitoringStartedOn": "2026-12-01",
  "apps": [{"serviceId":"com.spotify.music","subscriptionId":"<owned-subscription-uuid>"}]
}
```

The response is `{deviceId,deviceToken}`. Store the token securely on the device. It is returned once; only its SHA-256 hash is retained. It cannot access other APIs or upload without the user's login. App selection is immutable for a device connection; repeated registration creates another connection, not a retry of the old registration. Revoking all connections does not delete the historical identity mapping.

Upload example:

```json
{
  "deviceId": "<registered-device-uuid>",
  "events": [{
    "eventId":"<random-event-uuid>",
    "serviceId":"com.spotify.music",
    "day":"2026-12-02",
    "observedSeconds":0,
    "dayCoverage":"FULL_DAY"
  }]
}
```

Do not send zeros for absent observations. `FULL_DAY` is a collector report, not independent attestation. Partial-day zeros stay partial, and an unreported day remains unknown. A batch error rolls back every row. Per-user locking uses the same order as consent revocation, so ingestion and revocation serialize.

## Summaries and Fori

Spring Boot assembles owner-scoped inputs for private `POST /v1/usage/summarize` using the shared AI service token. Python calls the existing `analyze_usage` implementation. Its per-device summaries preserve missing days, not-monitored days, partial days, verified-zero days, time-zone mismatches, revocations, stale syncs, and overlap bounds. `synced_through` is conservatively derived from the latest accepted app/day. No eligibility policy is passed, so this feature cannot assert `ADEQUATE_FOR_WINDOW`. The backend marks intake rows `PARTIAL` rather than trusting a client-wide coverage claim.

The read-only `get_usage_summary(subscription_id?)` tool (omit the ID for one account-wide overview) uses the same service; invalid and foreign subscription IDs never reach Python. Tool prompts require stating coverage limits and prohibit adding overlapping device totals. Existing value assessments remain unchanged: wiring usage into value-policy eligibility is a later feature.

V15 extends the existing V1/V2 tables. Historical merchant-only rows are retained but are not silently assigned to a subscription. Privacy export includes device selections and usage provenance, never tokens/hashes. Account deletion cascades to the new data.

## Client work remaining

The native Android collector must request Usage Access from OS Settings, read only selected packages, establish monitoring dates, aggregate completed local days, report full versus partial coverage honestly, persist stable event IDs for retries, store the returned credential securely, and call these APIs. No browser history, raw unrelated app activity, iOS usage collector, or native permission UI is included in this backend slice.
