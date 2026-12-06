package com.fortis.discovery;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * STEP 4 — The optional JSON body of POST /v1/discoveries/{id}/confirm: the user's corrections.
 *
 * Every field is optional. null = "keep what the agent proposed". Example — the agent missed the
 * renewal date and read the plan wrong:
 *   {"plan": "Pro", "renewalDate": "2026-12-21"}
 *
 * The annotations are the same kind as in ReceiptRequest: checked by @Valid -> 400 if broken.
 */
public record DiscoveryCorrections(
        @Size(min = 1, max = 200) String merchant,
        @Size(min = 1, max = 200) String plan,
        @Pattern(regexp = "^\\d{1,15}(\\.\\d{1,4})?$", message = "amount must be a decimal like 110.00") String amount,
        @Pattern(regexp = "^[A-Z]{3}$", message = "currency must be a 3-letter ISO code like MAD") String currency,
        @Pattern(regexp = "^(WEEKLY|MONTHLY|QUARTERLY|SEMIANNUAL|ANNUAL|BIENNIAL|IRREGULAR|UNKNOWN)$",
                message = "billingCycle is not a known billing cycle") String billingCycle,
        LocalDate renewalDate,
        LocalDate chargeDate) {

    /** No corrections at all (the body was empty). */
    public static final DiscoveryCorrections NONE = new DiscoveryCorrections(null, null, null, null, null, null, null);

    /**
     * The agent's fields with the user's corrections on top.
     * Example: proposed {merchant=Canva, plan=Pr0}, corrections {plan=Pro} -> {merchant=Canva, plan=Pro}.
     */
    public Map<String, String> applyTo(Map<String, String> proposed) {
        Map<String, String> merged = new LinkedHashMap<>(proposed);
        put(merged, DiscoveryFields.MERCHANT, merchant);
        put(merged, DiscoveryFields.PLAN, plan);
        put(merged, DiscoveryFields.AMOUNT, amount);
        put(merged, DiscoveryFields.CURRENCY, currency);
        put(merged, DiscoveryFields.BILLING_CYCLE, billingCycle);
        put(merged, DiscoveryFields.RENEWAL_DATE, renewalDate == null ? null : renewalDate.toString());
        put(merged, DiscoveryFields.CHARGE_DATE, chargeDate == null ? null : chargeDate.toString());
        return merged;
    }

    private static void put(Map<String, String> map, String key, String value) {
        if (value != null) {
            map.put(key, value.strip());
        }
    }
}
