package com.fortis.ingestion;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Receipt intake: the front door where receipts enter Fortis (ARCHITECTURE.md §11.1, §18 step 3).
 *
 * Step 1: it only sends back what it received, to prove the JSON round trip works.
 * Next steps add validation, a service, storage and idempotency.
 */
@RestController
public class ReceiptController {

    @PostMapping("/v1/evidence/receipts")
    public ReceiptRequest receive(@RequestBody ReceiptRequest request) {
        return request;
    }
}
