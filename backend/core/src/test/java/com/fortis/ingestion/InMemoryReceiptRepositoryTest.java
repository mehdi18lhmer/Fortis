package com.fortis.ingestion;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

/**
 * STEP 7 — Checks the storage promise from ReceiptRepository: one receipt per (user, key).
 * JdbcReceiptRepositoryTest checks the SAME promises against PostgreSQL.
 */
class InMemoryReceiptRepositoryTest {

    private static final UUID USER = UUID.fromString("00000000-0000-4000-8000-0000000000aa");
    private static final UUID OTHER = UUID.fromString("00000000-0000-4000-8000-0000000000bb");

    private final InMemoryReceiptRepository repository = new InMemoryReceiptRepository();
    private final Instant now = Instant.parse("2026-11-28T10:00:00Z");

    @Test
    void savesANewReceiptAndFindsItById() {
        Receipt receipt = Receipt.newReceipt(USER, "key-0000001", "Canva Pro 110 MAD", now);

        assertThat(repository.saveIfAbsent(receipt, "Canva Pro 110 MAD")).isSameAs(receipt);
        assertThat(repository.findById(USER, receipt.id())).contains(receipt);
    }

    @Test
    void keepsTheFirstReceiptWhenTheKeyIsAlreadyUsed() {
        Receipt first = Receipt.newReceipt(USER, "key-0000002", "Canva Pro 110 MAD", now);
        Receipt second = Receipt.newReceipt(USER, "key-0000002", "Canva Pro 110 MAD", now);
        repository.saveIfAbsent(first, "Canva Pro 110 MAD");

        assertThat(repository.saveIfAbsent(second, "Canva Pro 110 MAD")).isSameAs(first);
        assertThat(repository.findById(USER, second.id())).isEmpty(); // the second one was NOT stored
    }

    @Test
    void anotherUserCanUseTheSameKeyAndCannotReadMyReceipt() {
        Receipt mine = Receipt.newReceipt(USER, "key-0000004", "Canva Pro 110 MAD", now);
        Receipt theirs = Receipt.newReceipt(OTHER, "key-0000004", "Netflix 99 MAD", now);

        assertThat(repository.saveIfAbsent(mine, "Canva Pro 110 MAD")).isSameAs(mine);
        assertThat(repository.saveIfAbsent(theirs, "Netflix 99 MAD")).isSameAs(theirs);
        assertThat(repository.findById(OTHER, mine.id())).isEmpty();
    }

    @Test
    void unknownIdIsEmptyNotNull() {
        assertThat(repository.findById(USER, UUID.randomUUID())).isEmpty();
    }

    @Test
    void aReceiptObjectNeverContainsTheReceiptText() {
        Receipt receipt = Receipt.newReceipt(USER, "key-0000003", "secret personal text", now);
        assertThat(receipt.toString()).doesNotContain("secret personal text");
    }

    @Test
    void receivedAtIsCutToMicrosecondsLikePostgres() {
        Receipt receipt = Receipt.newReceipt(USER, "key-0000005", "x", Instant.parse("2026-11-28T10:00:00.123456789Z"));
        assertThat(receipt.receivedAt()).isEqualTo(Instant.parse("2026-11-28T10:00:00.123456Z"));
    }
}
