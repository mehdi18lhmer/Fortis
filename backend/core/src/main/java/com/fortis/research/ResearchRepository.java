package com.fortis.research;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.databind.json.JsonMapper;

/** research_lookups + research_findings. Public price facts: no owner; requested_by is only for rate limits. */
@Repository
public class ResearchRepository {

    public record Lookup(UUID id, String provider, String providerName, String country, String status,
            Instant requestedAt, Instant completedAt, int findingsCount, int verifiedCount, String domainsVersion,
            String errorCode) {

        public boolean queued() {
            return "QUEUED".equals(status);
        }
    }

    /** What the price check needs from the user's subscription. */
    public record SubscriptionFacts(String merchant, String plan, BigDecimal amount, String currency, String billingCycle) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public ResearchRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public Optional<SubscriptionFacts> subscription(UUID userId, UUID subscriptionId) {
        return jdbc.sql("""
                        SELECT m.normalized_name AS merchant, s.plan, s.amount, s.currency, s.billing_cycle
                          FROM subscriptions s JOIN merchants m ON m.id = s.merchant_id
                         WHERE s.user_id = :u AND s.id = :id""")
                .param("u", userId).param("id", subscriptionId)
                .query((rs, n) -> new SubscriptionFacts(rs.getString("merchant"), rs.getString("plan"),
                        rs.getBigDecimal("amount"), rs.getString("currency"), rs.getString("billing_cycle")))
                .optional();
    }

    private static final String LOOKUP_COLUMNS = """
            id, provider, provider_name, country, status, requested_at, completed_at, findings_count, verified_count,
            domains_version, error_code""";

    /** Latest lookup for this provider and country, whatever its status. */
    public Optional<Lookup> latest(String provider, String country) {
        return jdbc.sql("SELECT " + LOOKUP_COLUMNS + " FROM research_lookups WHERE provider = :p AND country = :c "
                        + "ORDER BY requested_at DESC, id LIMIT 1")
                .param("p", provider).param("c", country).query(ResearchRepository::lookup).optional();
    }

    /** Latest lookup that finished with an answer (COMPLETED / NO_FINDINGS / NOT_SUPPORTED). */
    public Optional<Lookup> latestAnswered(String provider, String country) {
        return jdbc.sql("SELECT " + LOOKUP_COLUMNS + " FROM research_lookups WHERE provider = :p AND country = :c "
                        + "AND status IN ('COMPLETED', 'NO_FINDINGS', 'NOT_SUPPORTED') ORDER BY completed_at DESC, id LIMIT 1")
                .param("p", provider).param("c", country).query(ResearchRepository::lookup).optional();
    }

    public Optional<Lookup> find(UUID id) {
        return jdbc.sql("SELECT " + LOOKUP_COLUMNS + " FROM research_lookups WHERE id = :id")
                .param("id", id).query(ResearchRepository::lookup).optional();
    }

    public int requestsSince(UUID userId, Instant since) {
        return jdbc.sql("SELECT count(*) FROM research_lookups WHERE requested_by = :u AND requested_at > :t")
                .param("u", userId).param("t", Timestamp.from(since)).query(Integer.class).single();
    }

    /** A new queued lookup; empty when another one for this provider and country is already queued. */
    public Optional<UUID> insertQueued(String provider, String providerName, String country, UUID requestedBy, Instant now) {
        return jdbc.sql("""
                        INSERT INTO research_lookups (provider, provider_name, country, status, requested_by, requested_at)
                        VALUES (:p, :n, :c, 'QUEUED', :u, :now)
                        ON CONFLICT (provider, country) WHERE status = 'QUEUED' DO NOTHING
                        RETURNING id""")
                .param("p", provider).param("n", providerName).param("c", country).param("u", requestedBy)
                .param("now", Timestamp.from(now)).query(UUID.class).optional();
    }

    public void finish(UUID id, String status, int findings, int verified, String domainsVersion, String errorCode, Instant now) {
        jdbc.sql("""
                        UPDATE research_lookups SET status = :s, completed_at = :now, findings_count = :f, verified_count = :v,
                               domains_version = :d, error_code = :e
                         WHERE id = :id AND status = 'QUEUED'""")
                .param("s", status).param("now", Timestamp.from(now)).param("f", findings).param("v", verified)
                .param("d", domainsVersion).param("e", errorCode).param("id", id).update();
    }

    public void insertFinding(UUID lookupId, String provider, String country, LookupResponse.Finding f, String domainsVersion,
            Instant now, Instant expiresAt) {
        jdbc.sql("""
                        INSERT INTO research_findings (lookup_id, provider, plan, country, claim_type, claimed_amount, currency,
                                                       billing_cycle, tax_treatment, claim_json, source_url, source_domain,
                                                       source_kind, retrieved_at, verified_at, expires_at, status)
                        VALUES (:l, :p, :plan, :c, 'PLAN_PRICE', :amount, :cur, :cycle, :tax, CAST(:claim AS jsonb), :url, :domain,
                                :kind, :now, :verifiedAt, :expires, :status)""")
                .param("l", lookupId).param("p", provider).param("plan", f.plan()).param("c", country)
                .param("amount", new BigDecimal(f.amount())).param("cur", f.currency()).param("cycle", f.billingCycle())
                .param("tax", f.taxTreatment())
                .param("claim", json.writeValueAsString(Map.of("quote", f.quote(), "official", f.official(),
                        "domainsVersion", domainsVersion == null ? "" : domainsVersion)))
                .param("url", f.sourceUrl()).param("domain", f.sourceDomain())
                .param("kind", f.official() ? "OFFICIAL_PROVIDER" : "OTHER")
                .param("now", Timestamp.from(now)).param("verifiedAt", f.verified() ? Timestamp.from(now) : null)
                .param("expires", Timestamp.from(expiresAt))
                .param("status", f.verified() ? "VERIFIED" : "PENDING_VERIFICATION")
                .update();
    }

    /** Verified, unexpired prices found by one lookup, cheapest first per plan. */
    public List<PriceCheckView.OfficialPrice> verifiedPrices(UUID lookupId, Instant now) {
        return jdbc.sql("""
                        SELECT plan, claimed_amount, currency, billing_cycle, tax_treatment, source_url, source_domain, retrieved_at
                          FROM research_findings
                         WHERE lookup_id = :l AND status = 'VERIFIED' AND expires_at > :now
                         ORDER BY claimed_amount, plan""")
                .param("l", lookupId).param("now", Timestamp.from(now))
                .query((rs, n) -> new PriceCheckView.OfficialPrice(rs.getString("plan"),
                        PriceComparison.plain(rs.getBigDecimal("claimed_amount")), rs.getString("currency"),
                        rs.getString("billing_cycle"), rs.getString("tax_treatment"), rs.getString("source_url"),
                        rs.getString("source_domain"), rs.getTimestamp("retrieved_at").toInstant(), false))
                .list();
    }

    public int unverifiedCount(UUID lookupId) {
        return jdbc.sql("SELECT count(*) FROM research_findings WHERE lookup_id = :l AND status <> 'VERIFIED'")
                .param("l", lookupId).query(Integer.class).single();
    }

    public void insertAgentRun(UUID lookupId, LookupResponse.Agent agent, int searches, String status) {
        jdbc.sql("""
                        INSERT INTO agent_runs (user_id, agent_role, request_id, model_id, prompt_version, agent_version,
                                                tool_names_json, status, latency_ms, input_ref)
                        VALUES (NULL, 'RESEARCH', :r, :m, :p, :v, CAST(:tools AS jsonb), :s, :lat, :ref)
                        ON CONFLICT (agent_role, request_id) DO NOTHING""")
                .param("r", lookupId.toString()).param("m", agent.modelId()).param("p", agent.promptVersion())
                .param("v", agent.agentVersion())
                .param("tools", json.writeValueAsString(java.util.Collections.nCopies(Math.max(0, Math.min(searches, 20)), "web_search")))
                .param("s", status).param("lat", agent.latencyMs()).param("ref", "research_lookups:" + lookupId)
                .update();
    }

    private static Lookup lookup(ResultSet rs, int n) throws SQLException {
        Timestamp completed = rs.getTimestamp("completed_at");
        return new Lookup(rs.getObject("id", UUID.class), rs.getString("provider"), rs.getString("provider_name"),
                rs.getString("country"), rs.getString("status"), rs.getTimestamp("requested_at").toInstant(),
                completed == null ? null : completed.toInstant(), rs.getInt("findings_count"), rs.getInt("verified_count"),
                rs.getString("domains_version"), rs.getString("error_code"));
    }
}
