package com.fortis.usage;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class UsageRepository {
    private final JdbcClient jdbc;
    public UsageRepository(JdbcClient jdbc) { this.jdbc=jdbc; }
    public void lockUser(UUID user) {
        jdbc.sql("SELECT id FROM users WHERE id=:u FOR NO KEY UPDATE").param("u",user).query(UUID.class).single();
    }
    public boolean ownsSubscription(UUID user, UUID sub) {
        return jdbc.sql("SELECT EXISTS(SELECT 1 FROM subscriptions WHERE user_id=:u AND id=:s)")
                .param("u",user).param("s",sub).query(Boolean.class).single();
    }
    public boolean appConsented(UUID user,String service) {
        return jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM consents WHERE user_id=:u AND source_type='ANDROID_USAGE'
                AND purpose='USAGE_MONITORING' AND revoked_at IS NULL
                AND (NOT jsonb_exists(scope_json,'apps') OR (jsonb_typeof(scope_json->'apps')='array' AND jsonb_exists(scope_json->'apps',:service))))
                """).param("u",user).param("service",service).query(Boolean.class).single();
    }
    public int recentDevices(UUID user,java.time.Instant cutoff) {
        return jdbc.sql("SELECT count(*) FROM devices WHERE user_id=:u AND (revoked_at IS NULL OR revoked_at>=:cutoff) AND usage_token_hash IS NOT NULL")
                .param("u",user).param("cutoff",cutoff.atOffset(java.time.ZoneOffset.UTC)).query(Integer.class).single();
    }
    public UUID insertDevice(UUID user, UsageRequests.Register r, byte[] hash) {
        return jdbc.sql("""
                INSERT INTO devices(user_id,platform,usage_token_hash,usage_time_zone,monitoring_started_on)
                VALUES (:u,'ANDROID',:h,:z,:d) RETURNING id
                """).param("u",user).param("h",hash).param("z",r.timeZone()).param("d",r.monitoringStartedOn()).query(UUID.class).single();
    }
    public void selectApp(UUID user,UUID device,UsageRequests.App app) {
        // The user's explicit selection supplies the identity; merchant names are never guessed.
        Optional<UUID> mapped=jdbc.sql("SELECT subscription_id FROM service_identity_map WHERE user_id=:u AND service_id=:s AND status='ACTIVE'")
                .param("u",user).param("s",app.serviceId()).query(UUID.class).optional();
        if(mapped.isPresent() && !mapped.get().equals(app.subscriptionId())) throw UsageService.conflict("App is already mapped to another subscription.");
        if(mapped.isEmpty()) jdbc.sql("INSERT INTO service_identity_map(user_id,service_id,subscription_id,mapping_source) VALUES (:u,:s,:sub,'USER_CONFIRMED')")
                .param("u",user).param("s",app.serviceId()).param("sub",app.subscriptionId()).update();
        jdbc.sql("INSERT INTO device_usage_apps(user_id,device_id,service_id,subscription_id) VALUES (:u,:d,:s,:sub)")
                .param("u",user).param("d",device).param("s",app.serviceId()).param("sub",app.subscriptionId()).update();
    }
    public record Device(byte[] hash,String timeZone,LocalDate started,OffsetDateTime revoked) {}
    public Optional<Device> device(UUID user,UUID device) {
        return jdbc.sql("SELECT usage_token_hash,usage_time_zone,monitoring_started_on,revoked_at FROM devices WHERE user_id=:u AND id=:d FOR UPDATE")
                .param("u",user).param("d",device).query((r,n)->new Device(r.getBytes(1),r.getString(2),r.getObject(3,LocalDate.class),r.getObject(4,OffsetDateTime.class))).optional();
    }
    public List<Map<String,Object>> devices(UUID user) {
        return jdbc.sql("SELECT id,platform,usage_time_zone AS \"timeZone\",monitoring_started_on AS \"monitoringStartedOn\",last_seen_at AS \"lastSeenAt\",revoked_at AS \"revokedAt\" FROM devices WHERE user_id=:u ORDER BY created_at,id")
                .param("u",user).query().listOfRows();
    }
    public void revoke(UUID user,UUID device) {
        jdbc.sql("UPDATE devices SET revoked_at=COALESCE(revoked_at,now()) WHERE user_id=:u AND id=:d")
                .param("u",user).param("d",device).update();
    }
    public Optional<UUID> selected(UUID user,UUID device,String service) {
        return jdbc.sql("SELECT subscription_id FROM device_usage_apps WHERE user_id=:u AND device_id=:d AND service_id=:s")
                .param("u",user).param("d",device).param("s",service).query(UUID.class).optional();
    }
    public boolean insertEvent(UUID user,UUID device,UUID sub,String zone,UsageRequests.Event e) {
        var old=jdbc.sql("""
                SELECT device_id,service_id,day,observed_seconds,day_coverage FROM usage_daily
                WHERE user_id=:u AND event_id=:e
                """).param("u",user).param("e",e.eventId()).query().listOfRows().stream().findFirst();
        if(old.isPresent()) {
            var row=old.get();
            if(!device.equals(row.get("device_id")) || !e.serviceId().equals(row.get("service_id"))
                    || !e.day().equals(((java.sql.Date)row.get("day")).toLocalDate())
                    || !e.observedSeconds().equals(row.get("observed_seconds")) || !e.dayCoverage().equals(row.get("day_coverage")))
                throw UsageService.conflict("Event id was already used with different content.");
            return false;
        }
        boolean dayExists=jdbc.sql("SELECT EXISTS(SELECT 1 FROM usage_daily WHERE user_id=:u AND device_id=:d AND service_id=:s AND day=:day)")
                .param("u",user).param("d",device).param("s",e.serviceId()).param("day",e.day()).query(Boolean.class).single();
        if(dayExists) throw UsageService.conflict("Usage was already received for this app and day.");
        jdbc.sql("""
                INSERT INTO usage_daily(user_id,device_id,merchant_id,subscription_id,service_id,day,
                observed_seconds,coverage,quality,event_id,source,time_zone,day_coverage)
                SELECT :u,:d,merchant_id,id,:s,:day,:seconds,'PARTIAL','UNKNOWN',:event,'ANDROID_USAGE_STATS',:z,:coverage
                FROM subscriptions WHERE user_id=:u AND id=:sub
                """).param("u",user).param("d",device).param("sub",sub).param("s",e.serviceId()).param("day",e.day())
                .param("seconds",e.observedSeconds()).param("event",e.eventId()).param("z",zone).param("coverage",e.dayCoverage()).update();
        return true;
    }
    public void seen(UUID user,UUID device) {
        jdbc.sql("UPDATE devices SET last_seen_at=now() WHERE user_id=:u AND id=:d").param("u",user).param("d",device).update();
    }
    public List<Map<String,Object>> coverage(UUID user,UUID sub,java.time.Instant cutoff) {
        return dates(jdbc.sql("""
                SELECT d.id::text AS device_id,a.service_id,a.subscription_id,d.usage_time_zone AS time_zone,
                d.monitoring_started_on, (d.revoked_at AT TIME ZONE d.usage_time_zone)::date AS revoked_on,
                (SELECT max(u.day) FROM usage_daily u WHERE u.user_id=d.user_id AND u.device_id=d.id AND u.service_id=a.service_id) AS synced_through
                FROM devices d JOIN device_usage_apps a ON a.user_id=d.user_id AND a.device_id=d.id
                WHERE a.user_id=:u AND (:s::uuid IS NULL OR a.subscription_id=:s)
                AND (d.revoked_at IS NULL OR d.revoked_at>=:cutoff) ORDER BY d.id,a.service_id
                """).param("u",user).param("s",sub).param("cutoff",cutoff.atOffset(java.time.ZoneOffset.UTC)).query().listOfRows());
    }
    private static List<Map<String,Object>> dates(List<Map<String,Object>> rows) {
        return rows.stream().map(row -> {
            Map<String,Object> copy=new LinkedHashMap<>(row);
            copy.replaceAll((key,value)->value instanceof java.sql.Date d ? d.toLocalDate() : value);
            return copy;
        }).toList();
    }
    public List<Map<String,Object>> rows(UUID user,UUID sub,LocalDate start,LocalDate end,java.time.Instant cutoff) {
        return dates(jdbc.sql("""
                SELECT u.event_id,u.device_id::text AS device_id,u.service_id,u.day,u.time_zone,u.observed_seconds,u.day_coverage
                FROM usage_daily u JOIN devices d ON d.id=u.device_id AND d.user_id=u.user_id
                WHERE u.user_id=:u AND (:s::uuid IS NULL OR u.subscription_id=:s) AND u.service_id IS NOT NULL AND u.day BETWEEN :start AND :end
                AND (d.revoked_at IS NULL OR d.revoked_at>=:cutoff)
                ORDER BY device_id,service_id,day
                """).param("u",user).param("s",sub).param("start",start).param("end",end).param("cutoff",cutoff.atOffset(java.time.ZoneOffset.UTC)).query().listOfRows());
    }
}
