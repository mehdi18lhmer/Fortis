package com.fortis.usage;
import java.util.Map;
import java.util.UUID;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import com.fortis.common.security.CurrentUser;

@RestController
public class UsageController {
    private final CurrentUser user;
    private final UsageService usage;
    public UsageController(CurrentUser user,UsageService usage) {this.user=user;this.usage=usage;}
    @PostMapping("/v1/devices/register") @ResponseStatus(HttpStatus.CREATED)
    public UsageService.Registered register(@Valid @RequestBody UsageRequests.Register request) {return usage.register(user.id(),request);}
    @GetMapping("/v1/devices") public Map<String,Object> devices() {return usage.devices(user.id());}
    @DeleteMapping("/v1/devices/{id}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@PathVariable UUID id) {usage.revoke(user.id(),id);}
    @PostMapping("/v1/usage/daily")
    public UsageService.Accepted ingest(@RequestHeader(name="X-Fortis-Device-Token",required=false) String token,
            @Valid @RequestBody UsageRequests.Batch batch) {return usage.ingest(user.id(),token,batch);}
    @GetMapping("/v1/subscriptions/{id}/usage")
    public Map<String,Object> summary(@PathVariable UUID id) {
        try {return usage.summary(user.id(),id);}
        catch(com.fortis.common.ai.AiServiceException e) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Usage summary temporarily unavailable.");
        }
    }
}
