package com.fortis.usage;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import com.fortis.consent.ConsentGate;
import com.fortis.consent.ConsentRequiredException;
import com.fortis.subscriptions.SubscriptionNotFoundException;
import com.fortis.users.UserRepository;

@Service
public class UsageService {
    private final UsageRepository repository;
    private final ConsentGate consents;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final UserRepository users;
    private final UsageClient client;
    private final SecureRandom random=new SecureRandom();
    public UsageService(UsageRepository repository,ConsentGate consents,TransactionTemplate tx,Clock clock,UserRepository users,UsageClient client) {
        this.repository=repository;this.consents=consents;this.tx=tx;this.clock=clock;this.users=users;this.client=client;
    }
    static ResponseStatusException conflict(String message) { return new ResponseStatusException(HttpStatus.CONFLICT,message); }
    private static ResponseStatusException bad(String message) { return new ResponseStatusException(HttpStatus.BAD_REQUEST,message); }
    private static ResponseStatusException unauthorized() { return new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Invalid or revoked device credential."); }
    private static byte[] hash(String token) {
        try {return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));}
        catch(NoSuchAlgorithmException e) {throw new IllegalStateException(e);}
    }
    private void consent(UUID user,String service) {
        if(!repository.appConsented(user,service)) throw new ConsentRequiredException("ANDROID_USAGE","USAGE_MONITORING",consents.currentPolicyVersion());
    }
    public record Registered(UUID deviceId,String deviceToken) {}
    public Registered register(UUID user,UsageRequests.Register r) {
        if(!UsageTimeZones.valid(r.timeZone())) throw bad("Use an IANA time zone.");
        LocalDate today=LocalDate.now(clock.withZone(ZoneId.of(r.timeZone())));
        if(r.monitoringStartedOn().isAfter(today) || r.monitoringStartedOn().isBefore(today.minusDays(90))) throw bad("Monitoring start must be within the last 90 days.");
        Set<String> apps=new HashSet<>();Set<UUID> subs=new HashSet<>();
        for(var app:r.apps()) if(!apps.add(app.serviceId()) || !subs.add(app.subscriptionId())) throw bad("Select each app and subscription once per device.");
        return tx.execute(status->{
            // Same lock order as ConsentService: revocation and intake cannot cross each other.
            repository.lockUser(user);
            consents.requireActive(user,"ANDROID_USAGE","USAGE_MONITORING");
            if(repository.recentDevices(user,clock.instant().minus(Duration.ofDays(32)))>=20) throw conflict("At most 20 active or recently revoked usage connections are supported in a 32-day window.");
            for(var app:r.apps()) {
                consent(user,app.serviceId());
                if(!repository.ownsSubscription(user,app.subscriptionId())) throw new SubscriptionNotFoundException();
            }
            byte[] bytes=new byte[32];random.nextBytes(bytes);
            String token=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            UUID id=repository.insertDevice(user,r,hash(token));
            for(var app:r.apps()) repository.selectApp(user,id,app);
            return new Registered(id,token);
        });
    }
    public Map<String,Object> devices(UUID user) { return Map.of("devices",repository.devices(user)); }
    public void revoke(UUID user,UUID device) {
        tx.executeWithoutResult(status->{
            repository.lockUser(user);
            if(repository.device(user,device).isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"No such device.");
            repository.revoke(user,device);
        });
    }
    public record Accepted(int accepted,int duplicates) {}
    public Accepted ingest(UUID user,String credential,UsageRequests.Batch batch) {
        if(credential==null || !credential.matches("[A-Za-z0-9_-]{43}")) throw unauthorized();
        return tx.execute(status->{
            repository.lockUser(user);
            var d=repository.device(user,batch.deviceId()).orElseThrow(UsageService::unauthorized);
            if(d.revoked()!=null || d.hash()==null || !MessageDigest.isEqual(hash(credential),d.hash())) throw unauthorized();
            consents.requireActive(user,"ANDROID_USAGE","USAGE_MONITORING");
            LocalDate today=LocalDate.now(clock.withZone(ZoneId.of(d.timeZone())));
            int accepted=0;
            for(var e:batch.events()) {
                consent(user,e.serviceId());
                UUID sub=repository.selected(user,batch.deviceId(),e.serviceId()).orElseThrow(()->bad("App was not selected for this device."));
                if(e.day().isBefore(d.started()) || !e.day().isBefore(today) || e.day().isBefore(today.minusDays(90)))
                    throw bad("Upload completed days within the monitoring period and the last 90 days.");
                if(repository.insertEvent(user,batch.deviceId(),sub,d.timeZone(),e)) accepted++;
            }
            repository.seen(user,batch.deviceId());
            return new Accepted(accepted,batch.events().size()-accepted);
        });
    }
    private record Snapshot(Map<String,Object> request,boolean monitoringEnabled,List<Map<String,Object>> selections) {}
    public Map<String,Object> accountSummary(UUID user) {return summary(user,null);}
    public Map<String,Object> summary(UUID user,UUID sub) {
        Snapshot snapshot=tx.execute(status->{
            if(sub!=null && !repository.ownsSubscription(user,sub)) throw new SubscriptionNotFoundException();
            String userZone=users.timeZone(user).getId();
            String zone=UsageTimeZones.valid(userZone)?userZone:"UTC";
            LocalDate end=LocalDate.now(clock.withZone(ZoneId.of(zone))).minusDays(1),start=end.minusDays(29);
            var coverage=repository.coverage(user,sub,clock.instant().minus(Duration.ofDays(32)));
            var selections=coverage.stream().map(c->Map.<String,Object>of("subscriptionId",c.get("subscription_id"),"serviceId",c.get("service_id"))).distinct().toList();
            coverage=coverage.stream().map(c->{Map<String,Object> copy=new LinkedHashMap<>(c);copy.remove("subscription_id");return copy;}).toList();
            var services=coverage.stream().map(c->(String)c.get("service_id")).distinct().toList();
            Map<String,Object> payload=new LinkedHashMap<>();
            payload.put("schema_version","ai-api-v1");payload.put("request_id",UUID.randomUUID().toString());
            payload.put("start",start);payload.put("end",end);payload.put("time_zone",zone);
            payload.put("service_ids",services);payload.put("devices",coverage);payload.put("rows",repository.rows(user,sub,start,end,clock.instant().minus(Duration.ofDays(32))));
            boolean monitoring=consents.isActive(user,"ANDROID_USAGE","USAGE_MONITORING")
                    && coverage.stream().anyMatch(c->c.get("revoked_on")==null && repository.appConsented(user,(String)c.get("service_id")));
            return new Snapshot(payload,monitoring,selections);
        });
        Map<String,Object> request=snapshot.request();
        var summary=((List<?>)request.get("devices")).isEmpty() ? Map.<String,Object>of("services",List.of()) : client.summarize(request); // outside the database transaction
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("subscriptionId",sub);result.put("start",request.get("start"));result.put("end",request.get("end"));
        result.put("timeZone",request.get("time_zone"));result.put("services",summary.get("services"));
        result.put("monitoringEnabled",snapshot.monitoringEnabled());
        result.put("selections",snapshot.selections());
        result.put("coverage",((List<?>)summary.get("services")).isEmpty()?"NONE_CONNECTED":"SEE_SERVICES");
        result.put("note","Observed activity on selected connected devices only. Missing data is unknown, not zero. Activity does not prove payment or value. Never add overlapping device totals.");
        return result;
    }
}
