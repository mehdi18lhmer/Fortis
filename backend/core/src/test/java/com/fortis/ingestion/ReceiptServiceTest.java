package com.fortis.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fortis.common.Sha256;
import com.fortis.common.outbox.InMemoryOutbox;
import com.fortis.common.outbox.OutboxEvent;
import com.fortis.support.AllowAllConsents;

/**
 * STEP 7 — Unit tests for the business rules.
 *
 * A UNIT test checks one class alone, without starting Spring: we build the objects ourselves
 * with "new". That makes these tests very fast (milliseconds) and very precise.
 * A fixed Clock means "now" is always the same instant, so we can check exact times.
 * The in-memory repository and outbox stand in for PostgreSQL here.
 */
class ReceiptServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-28T10:15:30Z");
    private static final UUID ALICE = UUID.fromString("00000000-0000-4000-8000-00000000a11c");
    private static final UUID BOB = UUID.fromString("00000000-0000-4000-8000-000000000b0b");

    private ReceiptService service;
    private InMemoryReceiptRepository repository;
    private InMemoryOutbox outbox;

    @BeforeEach // runs before EACH test: every test starts with an empty repository
    void setUp() {
        repository = new InMemoryReceiptRepository();
        outbox = new InMemoryOutbox();
        service = new ReceiptService(repository, outbox, Clock.fixed(NOW, ZoneOffset.UTC), new AllowAllConsents());
    }

    @Test
    void newKeyCreatesAReceiptOwnedByTheUser() {
        var result = service.receive(ALICE, new ReceiptRequest("key-0000001", "Canva Pro 110 MAD"));

        assertThat(result.created()).isTrue();
        assertThat(result.receipt().userId()).isEqualTo(ALICE);
        assertThat(result.receipt().status()).isEqualTo(ReceiptStatus.RECEIVED);
        assertThat(result.receipt().receivedAt()).isEqualTo(NOW);
        assertThat(result.receipt().contentSha256()).isEqualTo(Sha256.hex("Canva Pro 110 MAD"));
        assertThat(repository.findById(ALICE, result.receipt().id())).contains(result.receipt());
        assertThat(repository.textOf(result.receipt().id())).contains("Canva Pro 110 MAD");
    }

    @Test
    void aNewReceiptAddsOneEvidenceReceivedEventWithIdsOnly() {
        var result = service.receive(ALICE, new ReceiptRequest("key-0000001", "Canva Pro 110 MAD"));

        assertThat(outbox.events()).singleElement().satisfies(event -> {
            assertThat(event.eventType()).isEqualTo(OutboxEvent.EventTypes.EVIDENCE_RECEIVED);
            assertThat(event.aggregateId()).isEqualTo(result.receipt().id());
            assertThat(event.payload()).containsOnlyKeys("evidenceId", "userId");
            assertThat(event.payload().toString()).doesNotContain("Canva"); // never the receipt text
        });
    }

    @Test
    void sameKeyAndSameTextIsARetryAndReturnsTheFirstReceipt() {
        var first = service.receive(ALICE, new ReceiptRequest("key-0000002", "Canva Pro 110 MAD"));
        var retry = service.receive(ALICE, new ReceiptRequest("key-0000002", "Canva Pro 110 MAD"));

        assertThat(retry.created()).isFalse();
        assertThat(retry.receipt()).isEqualTo(first.receipt()); // same id, same time: nothing new saved
        assertThat(outbox.events()).hasSize(1); // a retry does not start discovery twice
    }

    @Test
    void sameKeyWithDifferentTextIsAConflict() {
        service.receive(ALICE, new ReceiptRequest("key-0000003", "Canva Pro 110 MAD"));

        assertThatThrownBy(() -> service.receive(ALICE, new ReceiptRequest("key-0000003", "Netflix 99 MAD")))
                .isInstanceOf(IdempotencyKeyConflictException.class)
                .hasMessageNotContaining("Netflix"); // the message never repeats the user's text
    }

    @Test
    void theKeyIsUniquePerUserNotForTheWholeApp() {
        var alice = service.receive(ALICE, new ReceiptRequest("same-key-01", "Canva Pro 110 MAD"));
        var bob = service.receive(BOB, new ReceiptRequest("same-key-01", "Netflix 99 MAD"));

        assertThat(alice.created()).isTrue();
        assertThat(bob.created()).isTrue(); // not a conflict: a different user
        assertThat(repository.findById(BOB, alice.receipt().id())).isEmpty(); // Bob cannot read Alice's
    }

    @Test
    void differentKeysCreateDifferentReceipts() {
        var a = service.receive(ALICE, new ReceiptRequest("key-000000a", "Canva Pro 110 MAD"));
        var b = service.receive(ALICE, new ReceiptRequest("key-000000b", "Canva Pro 110 MAD"));

        assertThat(a.created()).isTrue();
        assertThat(b.created()).isTrue();
        assertThat(a.receipt().id()).isNotEqualTo(b.receipt().id());
    }

    /**
     * The hardest case: many requests with the SAME key arrive at the SAME moment (a phone retrying
     * fast, or a double tap). Exactly ONE must be "created"; all the others must get that same receipt.
     * A CountDownLatch holds all threads at the starting line, then releases them together.
     */
    @Test
    void parallelRequestsWithTheSameKeyCreateExactlyOneReceipt() throws Exception {
        int threads = 32;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<ReceiptService.IntakeResult>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                Callable<ReceiptService.IntakeResult> task = () -> {
                    start.await();
                    return service.receive(ALICE, new ReceiptRequest("key-parallel", "Spotify 65 MAD"));
                };
                futures.add(pool.submit(task));
            }
            start.countDown(); // go!

            List<ReceiptService.IntakeResult> results = new ArrayList<>();
            for (var future : futures) {
                results.add(future.get());
            }
            assertThat(results).filteredOn(result -> result.created()).hasSize(1);
            assertThat(results).extracting(r -> r.receipt().id()).containsOnly(results.get(0).receipt().id());
            assertThat(outbox.events()).hasSize(1);
        } finally {
            pool.shutdownNow();
        }
    }
}
