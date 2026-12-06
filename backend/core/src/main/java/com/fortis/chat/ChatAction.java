package com.fortis.chat;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A button the app shows under an answer, so the user can ask another agent to work (ADR 0009).
 *
 * Chosen by Spring Boot from the tool results of the answer, by fixed rules: NEVER by the model. The model
 * keeps read-only tools (§13 "no model ever gets write authority"); only the user's tap starts anything,
 * through the existing endpoints and their limits.
 *
 *   CHECK_OFFICIAL_PRICE  research_plan_options found no current verified price for a subscription
 *                         (NOT_CHECKED, EXPIRED or FAILED) -> the app starts a price check (Research Agent)
 *   REVIEW_DISCOVERIES    get_pending_discoveries found proposals the user has not reviewed (Discovery Agent)
 *   ADD_RECEIPT           get_subscriptions found no subscription yet -> the app opens Add receipt
 *
 * @param subscriptionId CHECK_OFFICIAL_PRICE only
 * @param label          the provider name (CHECK_OFFICIAL_PRICE), else null
 * @param count          the number of proposals (REVIEW_DISCOVERIES), else null
 */
public record ChatAction(String type, String subscriptionId, String label, Integer count) {

    public static final String CHECK_OFFICIAL_PRICE = "CHECK_OFFICIAL_PRICE";
    public static final String REVIEW_DISCOVERIES = "REVIEW_DISCOVERIES";
    public static final String ADD_RECEIPT = "ADD_RECEIPT";

    static final int MAX_ACTIONS = 3;

    private static final Set<String> NO_CURRENT_PRICE = Set.of("NOT_CHECKED", "EXPIRED", "FAILED");

    /** The actions for an answer built from these tool results: deduplicated, in order, at most {@link #MAX_ACTIONS}. */
    static List<ChatAction> from(Collection<ChatStepRequest.ToolResult> results) {
        Set<ChatAction> actions = new LinkedHashSet<>();
        for (ChatStepRequest.ToolResult r : results) {
            Map<String, Object> c = r.content();
            if (c == null || c.containsKey("error")) {
                continue;
            }
            switch (r.name()) {
                case ChatTools.RESEARCH_PLAN_OPTIONS -> {
                    if (NO_CURRENT_PRICE.contains(c.get("checkStatus")) && c.get("subscriptionId") instanceof String id) {
                        actions.add(new ChatAction(CHECK_OFFICIAL_PRICE, id, (String) c.get("provider"), null));
                    }
                }
                case ChatTools.GET_PENDING_DISCOVERIES -> {
                    if (c.get("pendingReview") instanceof List<?> pending && !pending.isEmpty()) {
                        actions.add(new ChatAction(REVIEW_DISCOVERIES, null, null, pending.size()));
                    }
                }
                case ChatTools.GET_SUBSCRIPTIONS -> {
                    if (c.get("subscriptions") instanceof List<?> subs && subs.isEmpty()) {
                        actions.add(new ChatAction(ADD_RECEIPT, null, null, null));
                    }
                }
                default -> {
                }
            }
        }
        List<ChatAction> list = new ArrayList<>(actions);
        return List.copyOf(list.subList(0, Math.min(MAX_ACTIONS, list.size())));
    }
}
