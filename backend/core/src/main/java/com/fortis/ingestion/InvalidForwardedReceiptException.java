package com.fortis.ingestion;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

@ResponseStatus(HttpStatus.BAD_REQUEST)
final class InvalidForwardedReceiptException extends RuntimeException {
    InvalidForwardedReceiptException() {
        super("Forwarded receipt is invalid");
    }
}
