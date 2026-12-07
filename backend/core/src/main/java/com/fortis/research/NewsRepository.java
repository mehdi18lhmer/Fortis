package com.fortis.research;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.databind.json.JsonMapper;

/** news_checks and news_items (V22, ADR 0018). Shared by every user of a provider: nothing here is per user. */
@Repository
public class NewsRepository {

    public record Check(UUID id, String provider, String providerName, String country, String status, Instant requestedAt,
            Instant completedAt, int itemCount, String sourcesVersion, String errorCode) {

        public boolean queued() {
            return "QUEUED".equals(status);
        }
    }

    /** One stored article, as the app and Fori see it. */
    public record Item(String title, String url, String sourceDomain, boolean official, LocalDate publishedOn, String topic,
            String quote, Instant retrievedAt) {
    }

    private static final String COLUMNS = """
            id, provider, provider_name, country, status, requested_at, completed_at, item_count, sources_version, error_code""";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public NewsRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Latest check for this provider and country, whatever its status. */
    public Optional<Check> latest(String provider, String country) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM news_checks WHERE provider = :p AND country = :c "
                        + "ORDER BY requested_at DESC, id LIMIT 1")
                .param("p", provider).param("c", country).query(NewsRepository::check).optional();
    }

    /** Latest check that finished with an answer (COMPLETED / NO_FINDINGS). */
    public Optional<Check> latestAnswered(String provider, String country) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM news_checks WHERE provider = :p AND country = :c "
                        + "AND status IN ('COMPLETED', 'NO_FINDINGS') ORDER BY completed_at DESC, id LIMIT 1")
                .param("p", provider).param("c", country).query(NewsRepository::check).optional();
    }

    public Optional<Check> find(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM news_checks WHERE id = :id")
                .param("id", id).query(NewsRepository::check).optional();
    }

    /**
     * True while the check's job waits for the model's daily budget (its last attempt got HTTP 429 from the AI service;
     * ADR 0018 decision 8): it will run by itself later, not in the next minute.
     */
    public boolean waitingForQuota(UUID checkId) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM outbox_events
                                        WHERE idempotency_key = :key AND processed_at IS NULL AND error_status = 'AI_HTTP_429')
                        """)
                .param("key", "news-check:" + checkId).query(Boolean.class).single();
    }

    public int requestsSince(UUID userId, Instant since) {
        return jdbc.sql("SELECT count(*) FROM news_checks WHERE requested_by = :u AND requested_at > :t")
                .param("u", userId).param("t", Timestamp.from(since)).query(Integer.class).single();
    }

    /** A new queued check; empty when another one for this provider and country is already queued. */
    public Optional<UUID> insertQueued(String provider, String providerName, String country, UUID requestedBy, Instant now) {
        return jdbc.sql("""
                        INSERT INTO news_checks (provider, provider_name, country, status, requested_by, requested_at)
                        VALUES (:p, :n, :c, 'QUEUED', :u, :now)
                        ON CONFLICT (provider, country) WHERE status = 'QUEUED' DO NOTHING
                        RETURNING id""")
                .param("p", provider).param("n", providerName).param("c", country).param("u", requestedBy)
                .param("now", Timestamp.from(now)).query(UUID.class).optional();
    }

    public void finish(UUID id, String status, int items, String sourcesVersion, String errorCode, Instant now) {
        jdbc.sql("""
                        UPDATE news_checks SET status = :s, item_count = :n, sources_version = :v, error_code = :e,
                                               completed_at = :now
                         WHERE id = :id AND status = 'QUEUED'""")
                .param("s", status).param("n", items).param("v", sourcesVersion).param("e", errorCode)
                .param("now", Timestamp.from(now)).param("id", id).update();
    }

    /** @return false when the same article was already stored for this check */
    public boolean insertItem(Check check, NewsResponse.Item item, LocalDate publishedOn, Instant now) {
        return jdbc.sql("""
                        INSERT INTO news_items (check_id, provider, country, title, url, source_domain, official,
                                                published_on, topic, quote, retrieved_at)
                        VALUES (:check, :p, :c, :title, :url, :domain, :official, :published, :topic, :quote, :now)
                        ON CONFLICT (check_id, url) DO NOTHING""")
                .param("check", check.id()).param("p", check.provider()).param("c", check.country())
                .param("title", item.title()).param("url", item.url()).param("domain", item.sourceDomain())
                .param("official", item.official()).param("published", Date.valueOf(publishedOn)).param("topic", item.topic())
                .param("quote", item.quote()).param("now", Timestamp.from(now)).update() == 1;
    }

    /**
     * The provider's articles published on or after {@code since}, from every check: one row per article (its latest
     * copy), newest first.
     */
    public List<Item> recent(String provider, String country, LocalDate since, int limit) {
        return jdbc.sql("""
                        SELECT * FROM (
                            SELECT DISTINCT ON (url) title, url, source_domain, official, published_on, topic, quote, retrieved_at
                              FROM news_items
                             WHERE provider = :p AND country = :c AND published_on >= :since
                             ORDER BY url, retrieved_at DESC
                        ) latest
                         ORDER BY published_on DESC, official DESC, url
                         LIMIT :limit""")
                .param("p", provider).param("c", country).param("since", Date.valueOf(since)).param("limit", limit)
                .query((rs, n) -> new Item(rs.getString("title"), rs.getString("url"), rs.getString("source_domain"),
                        rs.getBoolean("official"), rs.getDate("published_on").toLocalDate(), rs.getString("topic"),
                        rs.getString("quote"), rs.getTimestamp("retrieved_at").toInstant()))
                .list();
    }

    /** Old checks (and their articles) are not shown any more: removed by the daily watch. @return rows removed */
    public int deleteFinishedBefore(Instant before) {
        return jdbc.sql("DELETE FROM news_checks WHERE status <> 'QUEUED' AND completed_at < :t")
                .param("t", Timestamp.from(before)).update();
    }

    public void insertAgentRun(UUID checkId, LookupResponse.Agent agent, int searches, String status) {
        jdbc.sql("""
                        INSERT INTO agent_runs (user_id, agent_role, request_id, model_id, prompt_version, agent_version,
                                                tool_names_json, status, latency_ms, input_ref)
                        VALUES (NULL, 'RESEARCH', :r, :m, :p, :v, CAST(:tools AS jsonb), :s, :lat, :ref)
                        ON CONFLICT (agent_role, request_id) DO NOTHING""")
                .param("r", checkId.toString()).param("m", agent.modelId()).param("p", agent.promptVersion())
                .param("v", agent.agentVersion())
                .param("tools", json.writeValueAsString(java.util.Collections.nCopies(Math.max(0, Math.min(searches, 20)), "web_search")))
                .param("s", status).param("lat", agent.latencyMs()).param("ref", "news_checks:" + checkId)
                .update();
    }

    private static Check check(ResultSet rs, int n) throws SQLException {
        Timestamp completed = rs.getTimestamp("completed_at");
        return new Check(rs.getObject("id", UUID.class), rs.getString("provider"), rs.getString("provider_name"),
                rs.getString("country"), rs.getString("status"), rs.getTimestamp("requested_at").toInstant(),
                completed == null ? null : completed.toInstant(), rs.getInt("item_count"), rs.getString("sources_version"),
                rs.getString("error_code"));
    }
}
