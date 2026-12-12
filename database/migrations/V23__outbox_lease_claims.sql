-- A worker may update an outbox event only while it owns the current, unexpired claim.
ALTER TABLE outbox_events
    ADD COLUMN claim_token UUID;
