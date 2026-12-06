package com.fortis.connections;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.fortis.common.security.CurrentUser;

/**
 * ARCHITECTURE.md §11.1 email connections:
 *   GET    /v1/connections                  {gmailAvailable, outlookAvailable, connections}: status, account, scopes, last scan
 *   POST   /v1/connections/email/start      {returnUri} -> 200 {authorizationUrl}; 403 consent-required,
 *                                           400 returnUri not the app's own link, 503 Gmail not available
 *   GET    /v1/connections/email/callback   Google's redirect (no Fortis login: the single-use state names
 *                                           the user) -> 302 to the app with ?gmail=connected|denied|failed,
 *                                           or a plain page when the link is unknown/expired/used
 *   POST   /v1/connections/email/scan       202 {connectionId}: a scan is queued (at most one pending)
 *   POST   /v1/connections/outlook/start    {returnUri} -> 200 {authorizationUrl}; requires Outlook consent
 *   GET    /v1/connections/outlook/callback Microsoft redirect; returns only an Outlook result to the app
 *   POST   /v1/connections/outlook/scan     202 {connectionId}: explicit manual scan, no initial/background scan
 *   DELETE /v1/connections/{id}             204: revoked at Google, secret deleted; 404 if not this user's
 */
@RestController
public class ConnectionController {

    private final ConnectionService service;
    private final OutlookConnectionService outlook;
    private final ConnectionRepository connections;
    private final CurrentUser currentUser;

    public ConnectionController(ConnectionService service, OutlookConnectionService outlook,
            ConnectionRepository connections, CurrentUser currentUser) {
        this.service = service;
        this.outlook = outlook;
        this.connections = connections;
        this.currentUser = currentUser;
    }

    public record StartRequest(@NotBlank @Size(max = 300) String returnUri) {
    }

    public record ConnectionList(boolean gmailAvailable, boolean outlookAvailable, boolean outlookScanPending,
            List<ConnectionView> connections) {
    }

    @GetMapping("/v1/connections")
    public ConnectionList list() {
        UUID userId = currentUser.id();
        return new ConnectionList(service.available(), outlook.available(), outlook.scanPending(userId), service.list(userId));
    }

    @PostMapping("/v1/connections/email/start")
    public Map<String, String> start(@Valid @RequestBody StartRequest request) {
        URI url = service.start(currentUser.id(), request.returnUri());
        return Map.of("authorizationUrl", url.toString());
    }

    @PostMapping("/v1/connections/outlook/start")
    public Map<String, String> startOutlook(@Valid @RequestBody StartRequest request) {
        URI url = outlook.start(currentUser.id(), request.returnUri());
        return Map.of("authorizationUrl", url.toString());
    }

    @GetMapping("/v1/connections/email/callback")
    public ResponseEntity<String> callback(@RequestParam(required = false) String state,
            @RequestParam(required = false) String code, @RequestParam(required = false) String error) {
        return service.callback(state, code, error)
                .map(app -> ResponseEntity.status(HttpStatus.FOUND).location(app).cacheControl(CacheControl.noStore())
                        .<String>build())
                .orElseGet(() -> ResponseEntity.status(HttpStatus.BAD_REQUEST).cacheControl(CacheControl.noStore())
                        .contentType(MediaType.TEXT_HTML)
                        .body("""
                                <!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width">
                                <title>Fortis</title></head><body style="font-family:system-ui;padding:24px">
                                <h1>This link has expired</h1><p>Go back to the Fortis app and connect Gmail again.</p>
                                </body></html>"""));
    }

    @GetMapping("/v1/connections/outlook/callback")
    public ResponseEntity<String> outlookCallback(@RequestParam(required = false) String state,
            @RequestParam(required = false) String code, @RequestParam(required = false) String error,
            @RequestParam(name = "error_subcode", required = false) String errorSubcode) {
        return outlook.callback(state, code, error, errorSubcode)
                .map(app -> ResponseEntity.status(HttpStatus.FOUND).location(app).cacheControl(CacheControl.noStore())
                        .<String>build())
                .orElseGet(() -> ResponseEntity.status(HttpStatus.BAD_REQUEST).cacheControl(CacheControl.noStore())
                        .contentType(MediaType.TEXT_HTML)
                        .body("""
                                <!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width">
                                <title>Fortis</title></head><body style="font-family:system-ui;padding:24px">
                                <h1>This link has expired</h1><p>Go back to the Fortis app and connect Outlook again.</p>
                                </body></html>"""));
    }

    @PostMapping("/v1/connections/email/scan")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String, String> scan() {
        return Map.of("connectionId", service.requestScan(currentUser.id()).toString());
    }

    @PostMapping("/v1/connections/outlook/scan")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String, String> scanOutlook() {
        return Map.of("connectionId", outlook.requestScan(currentUser.id()).toString());
    }

    @DeleteMapping("/v1/connections/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void disconnect(@PathVariable UUID id) {
        ConnectionRepository.Stored connection = connections.find(currentUser.id(), id)
                .orElseThrow(ConnectionExceptions.ConnectionNotFound::new);
        if (ConnectionRepository.GMAIL.equals(connection.provider())) {
            service.disconnect(currentUser.id(), id);
        } else if (ConnectionRepository.OUTLOOK.equals(connection.provider())) {
            outlook.disconnect(currentUser.id(), id);
        } else {
            throw new ConnectionExceptions.ConnectionNotFound();
        }
    }
}
