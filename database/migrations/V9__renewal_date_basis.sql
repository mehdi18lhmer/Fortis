-- Where a subscription's next_renewal date came from (ARCHITECTURE.md §8.3, §19.6).
--
-- The Monitoring Engine only plans a renewal reminder for a date whose source is known
-- (its DateBasis): written on validated evidence, entered by the user, or estimated (and
-- estimates are suppressed by default). Without this column every stored date would look
-- equally certain.
--
-- NULL means "source not recorded" (rows written before V9). The backend treats it like an
-- unknown date: no reminder is planned until a new receipt or the user confirms the date.
ALTER TABLE subscriptions
    ADD COLUMN next_renewal_basis TEXT,
    ADD CONSTRAINT subscriptions_renewal_basis_valid CHECK (
        next_renewal_basis IS NULL
        OR next_renewal_basis IN ('STATED_ON_EVIDENCE', 'USER_PROVIDED', 'ESTIMATED')
    ),
    -- A basis describes a date: no date, no basis.
    ADD CONSTRAINT subscriptions_renewal_basis_needs_date CHECK (
        next_renewal_basis IS NULL OR next_renewal IS NOT NULL
    );
