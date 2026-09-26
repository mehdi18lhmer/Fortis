# api-gateway

**Architecture placeholder — no service code.**

API entry boundary for the customer applications and staff portals: authenticated routing, request context and access-policy enforcement. Distinct customer/staff audiences and permissions must be designed before connecting private data.

The gateway does not own banking data or make financial decisions. Domain services must enforce their own authorization and invariants; passing the gateway is not blanket permission. Request IDs and trusted correlation context must continue through service calls and events.

`infra/edge` describes the surrounding DNS, CDN, WAF, ingress and network protections. This folder describes API behavior, avoiding duplicate ownership.

See [system architecture](../../docs/architecture/README.md).
