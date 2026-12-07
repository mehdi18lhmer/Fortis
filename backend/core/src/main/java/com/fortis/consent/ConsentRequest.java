package com.fortis.consent;

import java.util.Map;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * The body of POST /v1/consents (ARCHITECTURE.md §6.1, §11.1, §13 "consent per source and purpose").
 *
 * There is NO user field: the owner always comes from the logged-in user (§5).
 *
 * Only the sources and purposes the product can actually use are accepted. The database also
 * allows CATALOG, TRAINING and OTHER, but:
 *   - CATALOG is public data, not the user's, so it needs no consent;
 *   - TRAINING needs an approved purpose and policy first (§20 "no training on personal receipts
 *     without approved purpose, policy and consent"), so nobody can grant it yet;
 *   - OTHER says nothing about what the data is used for, so it cannot be an informed consent.
 *
 * @param sourceType    where the data comes from: EMAIL_RECEIPT, DOCUMENT_UPLOAD, ANDROID_USAGE,
 *                      PROVIDER_API, VOICE (ADR 0010), or PUSH_NOTIFICATION
 * @param purpose       what Fortis may do with it: DISCOVERY, USAGE_MONITORING, VALUE_ASSESSMENT,
 *                      RECOMMENDATIONS, NOTIFICATIONS, CHAT
 * @param scope         optional details of what exactly is allowed, e.g. {"apps": ["com.netflix"]}.
 *                      A JSON object; empty when the whole source is meant
 * @param policyVersion the version of the consent text the user READ and accepted. It must be the
 *                      current one (GET /v1/consents gives it), otherwise 409: the user must see the
 *                      new text before agreeing to it
 */
public record ConsentRequest(
        @NotNull(message = "sourceType is required")
        @Pattern(regexp = "^(EMAIL_RECEIPT|DOCUMENT_UPLOAD|ANDROID_USAGE|PROVIDER_API|VOICE|PUSH_NOTIFICATION)$",
                message = "sourceType must be EMAIL_RECEIPT, DOCUMENT_UPLOAD, ANDROID_USAGE, PROVIDER_API, VOICE or PUSH_NOTIFICATION")
        String sourceType,
        @NotNull(message = "purpose is required")
        @Pattern(regexp = "^(DISCOVERY|USAGE_MONITORING|VALUE_ASSESSMENT|RECOMMENDATIONS|NOTIFICATIONS|CHAT)$",
                message = "purpose must be DISCOVERY, USAGE_MONITORING, VALUE_ASSESSMENT, RECOMMENDATIONS,"
                        + " NOTIFICATIONS or CHAT")
        String purpose,
        @Size(max = 20, message = "scope must have at most 20 entries")
        Map<String, Object> scope,
        @NotBlank(message = "policyVersion is required")
        @Size(max = 64, message = "policyVersion must be at most 64 characters")
        String policyVersion) {
}
