package com.fortis.ingestion;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;

/**
 * STEP 1 — The same storage promises as InMemoryReceiptRepositoryTest, now against a REAL
 * PostgreSQL (Testcontainers). This is the test for your TODO in JdbcReceiptRepository.saveIfAbsent.
 *
 * Run only this class: ./mvnw test -Dtest=JdbcReceiptRepositoryTest
 */
@IntegrationTest
class JdbcReceiptRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-11-28T10:00:00.123456Z");

    @Autowired
    private ReceiptRepository repository;

    @Autowired
    private JdbcClient jdbc;

    private UUID user;

    @BeforeEach
    void newUser() {
        user = TestUsers.create(jdbc);
    }

    @Test
    void theAppUsesThePostgresRepository() {
        assertThat(repository).isInstanceOf(JdbcReceiptRepository.class);
    }

    @Test
    void savesTheEvidenceRowAndTheTextRow() {
        Receipt receipt = Receipt.newReceipt(user, "key-0000001", "Canva Pro 110 MAD", NOW);

        Receipt stored = repository.saveIfAbsent(receipt, "Canva Pro 110 MAD");

        assertThat(stored).isEqualTo(receipt);
        assertThat(repository.findById(user, receipt.id())).contains(receipt);

        var evidence = jdbc.sql("""
                        SELECT source_type, event_type, status, idempotency_key, content_sha256, evidence_ref
                          FROM evidence WHERE id = :id""")
                .param("id", receipt.id()).query().singleRow();
        assertThat(evidence).containsEntry("source_type", "PASTED_TEXT")
                .containsEntry("event_type", "OTHER")
                .containsEntry("status", "RECEIVED")
                .containsEntry("idempotency_key", "key-0000001")
                .containsEntry("content_sha256", receipt.contentSha256())
                .containsEntry("evidence_ref", "evidence_texts:" + receipt.id());

        var text = jdbc.sql("SELECT user_id, text, retention_until FROM evidence_texts WHERE evidence_id = :id")
                .param("id", receipt.id()).query().singleRow();
        assertThat(text.get("user_id")).isEqualTo(user);
        assertThat(text.get("text")).isEqualTo("Canva Pro 110 MAD");
        // retention = receivedAt + 90 days (fortis.evidence.text-retention)
        assertThat(((java.sql.Timestamp) text.get("retention_until")).toInstant()).isEqualTo(NOW.plus(Duration.ofDays(90)));
    }

    @Test
    void sameUserAndKeyReturnsTheFirstReceiptAndSavesNothingNew() {
        Receipt first = Receipt.newReceipt(user, "key-0000002", "Canva Pro 110 MAD", NOW);
        Receipt second = Receipt.newReceipt(user, "key-0000002", "Netflix 99 MAD", NOW.plusSeconds(5));
        repository.saveIfAbsent(first, "Canva Pro 110 MAD");

        Receipt stored = repository.saveIfAbsent(second, "Netflix 99 MAD");

        assertThat(stored).isEqualTo(first);
        assertThat(countEvidence(user)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT text FROM evidence_texts WHERE evidence_id = :id")
                .param("id", first.id()).query(String.class).single()).isEqualTo("Canva Pro 110 MAD");
    }

    @Test
    void anotherUserMayUseTheSameKeyAndCannotReadMyReceipt() {
        UUID other = TestUsers.create(jdbc);
        Receipt mine = Receipt.newReceipt(user, "shared-key-1", "Canva Pro 110 MAD", NOW);
        Receipt theirs = Receipt.newReceipt(other, "shared-key-1", "Netflix 99 MAD", NOW);

        assertThat(repository.saveIfAbsent(mine, "Canva Pro 110 MAD")).isEqualTo(mine);
        assertThat(repository.saveIfAbsent(theirs, "Netflix 99 MAD")).isEqualTo(theirs);
        assertThat(repository.findById(other, mine.id())).isEmpty();
        assertThat(repository.findById(user, theirs.id())).isEmpty();
    }

    @Test
    void unknownIdIsEmpty() {
        assertThat(repository.findById(user, UUID.randomUUID())).isEmpty();
    }

    /** 16 parallel saves with the same (user, key): PostgreSQL must keep exactly one. */
    @Test
    void parallelSavesWithTheSameKeyKeepExactlyOne() throws Exception {
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Receipt>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return repository.saveIfAbsent(Receipt.newReceipt(user, "key-parallel", "Spotify 65 MAD", NOW),
                            "Spotify 65 MAD");
                }));
            }
            start.countDown();
            List<UUID> ids = new ArrayList<>();
            for (var future : futures) {
                ids.add(future.get().id());
            }
            assertThat(ids).containsOnly(ids.get(0));
            assertThat(countEvidence(user)).isEqualTo(1);
            assertThat(jdbc.sql("SELECT count(*) FROM evidence_texts WHERE user_id = :u")
                    .param("u", user).query(Integer.class).single()).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    private int countEvidence(UUID userId) {
        return jdbc.sql("SELECT count(*) FROM evidence WHERE user_id = :u").param("u", userId).query(Integer.class).single();
    }
}
