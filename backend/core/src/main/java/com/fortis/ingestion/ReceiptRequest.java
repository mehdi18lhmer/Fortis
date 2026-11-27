package com.fortis.ingestion;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * The JSON body of POST /v1/evidence/receipts (ARCHITECTURE.md §11.1).
 *
 * The annotations are the input rules. They run only when the controller asks for it with @Valid.
 * A request that breaks any rule is rejected with 400 Bad Request before our code runs.
 *
 * @param idempotencyKey a unique key chosen by the client, so a retried request is not saved twice
 * @param text           the receipt text the user pasted or forwarded
 */
public record ReceiptRequest(

        @NotBlank(message = "idempotencyKey is required")
        @Size(min = KEY_MIN_LENGTH, max = KEY_MAX_LENGTH,
              message = "idempotencyKey must be 8 to 100 characters")
        @Pattern(regexp = "^[A-Za-z0-9._:-]+$",
                 message = "idempotencyKey may only contain letters, digits and . _ : -")
        String idempotencyKey,

        @NotBlank(message = "text is required")
        @Size(max = TEXT_MAX_LENGTH, message = "text must be at most 20000 characters")
        String text) {

    /** Short keys are easy to reuse by accident; 8 characters is the minimum. */
    public static final int KEY_MIN_LENGTH = 8;
    public static final int KEY_MAX_LENGTH = 100;

    /** Bounded input size (ARCHITECTURE.md §11.3): a long receipt is a few thousand characters. */
    public static final int TEXT_MAX_LENGTH = 20_000;
}
