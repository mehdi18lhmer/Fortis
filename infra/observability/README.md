# observability

**Architecture requirements only — nothing deployed or configured.**

OpenTelemetry traces/metrics/logs, Prometheus, Grafana, centralized logging, distributed tracing, alert management, on-call, SLOs and error budgets.

The diagram names P50/P95/P99 latency, throughput (TPS), transaction failure rate, Kafka consumer lag, database/Redis health, fraud-alert rate, AI latency/failure/fallback rates and human-override rate.

Request ID, trace ID and correlation ID must link synchronous calls, asynchronous events and audit evidence. Define redaction, access and retention for logs/traces; observation must not expose credentials or unrestricted customer records. SLO targets and alert thresholds remain to be chosen.
