package com.fortis.ingestion;

import jakarta.validation.Valid;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Receipt intake: the front door where receipts enter Fortis (ARCHITECTURE.md §11.1, §18 step 3).
 *
 * Step 1: it sends back what it received, to prove the JSON round trip works.
 * Step 2: input is validated (@Valid); invalid input gets 400 Bad Request.
 * Next steps add a service, storage and idempotency.
 */
@RestController // this class answer the http request 
public class ReceiptController {
    //Jackson is the library inside Spring that converts JSON ↔ Java objects. 
    // You don't call it yourself; Spring does

    @PostMapping("/v1/evidence/receipts")
    // Jackson: JSON → ReceiptRequest   (because of @RequestBody)
    // @Valid: check the rules written on ReceiptRequest first; if one fails, Spring answers 400
    // and this method never runs.
    public ReceiptRequest receive(@Valid @RequestBody ReceiptRequest request) {
        return request;
    }
}
