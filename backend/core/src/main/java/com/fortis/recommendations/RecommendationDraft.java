package com.fortis.recommendations;

import java.util.List;

/**
 * STEP B — A recommendation before it is stored.
 *
 * @param action      KEEP or REVIEW (the template never proposes DOWNGRADE, COMPARE_ALTERNATIVE or
 *                    CONSIDER_CANCELLATION: those need verified research or an approved policy)
 * @param explanation plain words for the user, built only from facts we hold
 * @param reasonCodes the policy's reasons + DETERMINISTIC_TEMPLATE
 */
public record RecommendationDraft(String action, String explanation, List<String> reasonCodes) {
}
