package com.fortis.connections;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.fortis.common.security.CurrentUser;

@RestController
public class ForwardingController {

    private final ForwardingService forwarding;
    private final CurrentUser currentUser;

    public ForwardingController(ForwardingService forwarding, CurrentUser currentUser) {
        this.forwarding = forwarding;
        this.currentUser = currentUser;
    }

    @GetMapping("/v1/connections/forwarding")
    public ForwardingService.Status status() {
        return forwarding.status(currentUser.id());
    }

    @PostMapping("/v1/connections/forwarding")
    public ForwardingService.Status enable() {
        return forwarding.enable(currentUser.id());
    }

    @DeleteMapping("/v1/connections/forwarding")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void disable() {
        forwarding.disable(currentUser.id());
    }
}
