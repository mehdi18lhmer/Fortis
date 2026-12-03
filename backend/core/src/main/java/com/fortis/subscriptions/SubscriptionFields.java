package com.fortis.subscriptions;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import com.fortis.discovery.DiscoveryFields;

/**
 * STEP 4 — The TYPED billing fields of a subscription, built from the (possibly user-corrected)
 * strings of a discovery candidate.
 *
 * Strings come in ("110.00", "MONTHLY", "2026-12-21"); real Java types go out (BigDecimal,
 * LocalDate). Money is BigDecimal, never double: 0.1 + 0.2 is not 0.3 in double (§19.8).
 *
 * @param merchant     required
 * @param plan         optional
 * @param amount       optional, but only together with currency
 * @param currency     optional, but only together with amount
 * @param billingCycle optional, one of DiscoveryFields.BILLING_CYCLES
 * @param renewalDate  optional
 * @param renewalDateBasis where renewalDate came from: STATED_ON_EVIDENCE (read from the receipt)
 *                     or USER_PROVIDED (the user typed or corrected it); null when there is no date.
 *                     Stored in subscriptions.next_renewal_basis (V9). The Monitoring Engine only
 *                     plans reminders for dates with a known basis.
 */
public record SubscriptionFields(
        String merchant,
        String plan,
        BigDecimal amount,
        String currency,
        String billingCycle,
        LocalDate renewalDate,
        String renewalDateBasis) {

    public static final String STATED_ON_EVIDENCE = "STATED_ON_EVIDENCE";
    public static final String USER_PROVIDED = "USER_PROVIDED";

    private static final Pattern CURRENCY = Pattern.compile("^[A-Z]{3}$");

    /** One problem with one field, sent back to the app in the 400 answer. */
    public record FieldProblem(String field, String message) {
    }

    /** Thrown when the final fields are not usable; ApiExceptionHandler answers 400 with the list. */
    public static class InvalidFieldsException extends RuntimeException {
        private final List<FieldProblem> problems;

        public InvalidFieldsException(List<FieldProblem> problems) {
            super("The confirmed subscription fields are invalid.");
            this.problems = List.copyOf(problems);
        }

        public List<FieldProblem> problems() {
            return problems;
        }
    }

    /**
     * Same as {@link #from(Map, boolean)} for a renewal date that was read from the evidence.
     */
    public static SubscriptionFields from(Map<String, String> values) {
        return from(values, false);
    }

    /**
     * Parses and checks the fields. Collects ALL problems first, so the app can show every bad
     * field at once instead of one per try.
     *
     * @param renewalDateFromUser true if the user typed or corrected the renewal date (then its
     *                            basis is USER_PROVIDED, otherwise STATED_ON_EVIDENCE)
     * @throws InvalidFieldsException if any field is unusable
     */
    public static SubscriptionFields from(Map<String, String> values, boolean renewalDateFromUser) {
        List<FieldProblem> problems = new ArrayList<>();

        String merchant = blankToNull(values.get(DiscoveryFields.MERCHANT));
        if (merchant == null) {
            problems.add(new FieldProblem("merchant", "merchant is required"));
        } else if (merchant.length() > 200) {
            problems.add(new FieldProblem("merchant", "merchant must be at most 200 characters"));
        }

        String plan = blankToNull(values.get(DiscoveryFields.PLAN));
        if (plan != null && plan.length() > 200) {
            problems.add(new FieldProblem("plan", "plan must be at most 200 characters"));
        }

        BigDecimal amount = null;
        String amountText = blankToNull(values.get(DiscoveryFields.AMOUNT));
        if (amountText != null) {
            try {
                amount = new BigDecimal(amountText);
                if (amount.signum() < 0 || amount.scale() > 4 || amount.precision() - amount.scale() > 15) {
                    problems.add(new FieldProblem("amount", "amount must be a non-negative decimal with at most 4 decimals"));
                }
            } catch (NumberFormatException e) {
                problems.add(new FieldProblem("amount", "amount must be a decimal like 110.00"));
            }
        }

        String currency = blankToNull(values.get(DiscoveryFields.CURRENCY));
        if (currency != null && !CURRENCY.matcher(currency).matches()) {
            problems.add(new FieldProblem("currency", "currency must be a 3-letter ISO code like MAD"));
        }
        if ((amountText == null) != (currency == null)) {
            problems.add(new FieldProblem(amountText == null ? "amount" : "currency",
                    "amount and currency must be given together"));
        }

        String cycle = blankToNull(values.get(DiscoveryFields.BILLING_CYCLE));
        if (cycle != null && !DiscoveryFields.BILLING_CYCLES.contains(cycle)) {
            problems.add(new FieldProblem("billingCycle", "billingCycle must be one of " + DiscoveryFields.BILLING_CYCLES));
        }

        LocalDate renewal = null;
        String renewalText = blankToNull(values.get(DiscoveryFields.RENEWAL_DATE));
        if (renewalText != null) {
            try {
                renewal = LocalDate.parse(renewalText);
            } catch (DateTimeParseException e) {
                problems.add(new FieldProblem("renewalDate", "renewalDate must be a date like 2026-12-21"));
            }
        }

        if (!problems.isEmpty()) {
            throw new InvalidFieldsException(problems);
        }
        String basis = renewal == null ? null : renewalDateFromUser ? USER_PROVIDED : STATED_ON_EVIDENCE;
        return new SubscriptionFields(merchant, plan, amount, currency, cycle, renewal, basis);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
