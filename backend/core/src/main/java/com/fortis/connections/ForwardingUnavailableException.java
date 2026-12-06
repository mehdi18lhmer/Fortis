package com.fortis.connections;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

@ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
final class ForwardingUnavailableException extends RuntimeException {
    ForwardingUnavailableException() {
        super("Receipt forwarding is not configured");
    }
}
