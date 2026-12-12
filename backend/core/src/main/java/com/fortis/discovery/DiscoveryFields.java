package com.fortis.discovery;

import java.util.List;

/**
 * Billing and payment-date fields the Discovery Agent may extract from a receipt (ARCHITECTURE.md §3.1).
 * The names are the JSON keys used by the Python service and stored in
 * discovery_candidates.proposed_fields_json. One list, so Java and Python cannot drift apart
 * silently: a new field must be added here on purpose.
 */
public final class DiscoveryFields {

    public static final String MERCHANT = "merchant";
    public static final String PLAN = "plan";
    public static final String AMOUNT = "amount";
    public static final String CURRENCY = "currency";
    public static final String BILLING_CYCLE = "billing_cycle";
    public static final String RENEWAL_DATE = "renewal_date";
    public static final String CHARGE_DATE = "charge_date";

    /** Core subscription fields required for a COMPLETE proposal; charge date is optional. */
    public static final List<String> CORE_FIELDS = List.of(MERCHANT, PLAN, AMOUNT, CURRENCY, BILLING_CYCLE, RENEWAL_DATE);

    /** All fields, in display order. */
    public static final List<String> ALL = List.of(MERCHANT, PLAN, AMOUNT, CURRENCY, BILLING_CYCLE, RENEWAL_DATE, CHARGE_DATE);

    /** Same list as the CHECK constraint subscriptions_billing_cycle_valid (V1 migration). */
    public static final List<String> BILLING_CYCLES = List.of(
            "WEEKLY", "MONTHLY", "QUARTERLY", "SEMIANNUAL", "ANNUAL", "BIENNIAL", "IRREGULAR", "UNKNOWN");

    private DiscoveryFields() {
    }
}
