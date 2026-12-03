package com.fortis.common;

import java.math.BigDecimal;

/**
 * Money for the JSON the app reads (ARCHITECTURE.md §11.3: "decimal money strings; keep null distinct
 * from 0").
 *
 * The database stores NUMERIC(19,4), so 59.99 comes back as 59.9900. For display we drop the useless
 * zeros but always keep two decimals: "59.99", "110.00", "9.9999" (a real 4-decimal price stays).
 * Never a double, never rounding a real digit away.
 */
public final class Money {

    private Money() {
    }

    /** @return the decimal string, or null when the amount is unknown (never "0") */
    public static String display(BigDecimal amount) {
        if (amount == null) {
            return null;
        }
        BigDecimal stripped = amount.stripTrailingZeros();
        return (stripped.scale() < 2 ? stripped.setScale(2) : stripped).toPlainString();
    }
}
