package com.fortis.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * STEP 7 — Unit tests for the business rules.
 *
 * A UNIT test checks one class alone, without starting Spring: we build the objects ourselves
 * with "new". That makes these tests very fast (milliseconds) and very precise.
 * A fixed Clock means "now" is always the same instant, so we can check exact times.
 */
class ReceiptServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-28T10:15:30Z");

    private ReceiptService service;
    private InMemoryReceiptRepository repository;

    @BeforeEach // runs before EACH test: every test starts with an empty repository
    void setUp() {
        repository = new InMemoryReceiptRepository();
        service = new ReceiptService(repository, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void newKeyCreatesAReceipt() {
        var result = service.receive(new ReceiptRequest("key-0000001", "Canva Pro 110 MAD"));

        assertThat(result.created()).isTrue();
        assertThat(result.receipt().status()).isEqualTo(ReceiptStatus.RECEIVED);
        assertThat(result.receipt().receivedAt()).isEqualTo(NOW);
        assertThat(result.receipt().text()).isEqualTo("Canva Pro 110 MAD");
        assertThat(repository.findById(result.receipt().id())).contains(result.receipt());
    }

    @Test
    void sameKeyAndSameTextIsARetryAndReturnsTheFirstReceipt() {
        var first = service.receive(new ReceiptRequest("key-0000002", "Canva Pro 110 MAD"));
        var retry = service.receive(new ReceiptRequest("key-0000002", "Canva Pro 110 MAD"));

        assertThat(retry.created()).isFalse();
        assertThat(retry.receipt()).isEqualTo(first.receipt()); // same id, same time: nothing new saved
    }

    @Test
    void sameKeyWithDifferentTextIsAConflict() {
        service.receive(new ReceiptRequest("key-0000003", "Canva Pro 110 MAD"));

        assertThatThrownBy(() -> service.receive(new ReceiptRequest("key-0000003", "Netflix 99 MAD")))
                .isInstanceOf(IdempotencyKeyConflictException.class)
                .hasMessageNotContaining("Netflix"); // the message never repeats the user's text
    }

    @Test
    void differentKeysCreateDifferentReceipts() {
        var a = service.receive(new ReceiptRequest("key-000000a", "Canva Pro 110 MAD"));
        var b = service.receive(new ReceiptRequest("key-000000b", "Canva Pro 110 MAD"));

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
                    return service.receive(new ReceiptRequest("key-parallel", "Spotify 65 MAD"));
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
        } finally {
            pool.shutdownNow();
        }
    }
}
