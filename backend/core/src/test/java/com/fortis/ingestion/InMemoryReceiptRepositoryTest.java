package com.fortis.ingestion;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

/**
 * STEP 7 — Checks the storage promise from ReceiptRepository: one receipt per key.
 * When the PostgreSQL version arrives (Day 10), it must pass the same checks.
 */
class InMemoryReceiptRepositoryTest {

    private final InMemoryReceiptRepository repository = new InMemoryReceiptRepository();
    private final Instant now = Instant.parse("2026-11-28T10:00:00Z");

    @Test
    void savesANewReceiptAndFindsItById() {
        Receipt receipt = Receipt.newReceipt("key-0000001", "Canva Pro 110 MAD", now);

        assertThat(repository.saveIfAbsent(receipt)).isSameAs(receipt);
        assertThat(repository.findById(receipt.id())).contains(receipt);
    }

    @Test
    void keepsTheFirstReceiptWhenTheKeyIsAlreadyUsed() {
        Receipt first = Receipt.newReceipt("key-0000002", "Canva Pro 110 MAD", now);
        Receipt second = Receipt.newReceipt("key-0000002", "Canva Pro 110 MAD", now);
        repository.saveIfAbsent(first);

        assertThat(repository.saveIfAbsent(second)).isSameAs(first);
        assertThat(repository.findById(second.id())).isEmpty(); // the second one was NOT stored
    }

    @Test
    void unknownIdIsEmptyNotNull() {
        assertThat(repository.findById(UUID.randomUUID())).isEmpty();
    }

    @Test
    void toStringNeverContainsTheReceiptText() {
        Receipt receipt = Receipt.newReceipt("key-0000003", "secret personal text", now);
        assertThat(receipt.toString()).doesNotContain("secret personal text");
    }
}
