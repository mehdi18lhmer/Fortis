package com.fortis.usage;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import com.fortis.common.ai.AiServiceException;

/** The private analyzer is a dependency boundary: never publish partial or out-of-scope reports. */
final class UsageSummaryValidation {
    private static final Set<String> COVERAGE=Set.of("UNKNOWN","NONE_CONNECTED","PARTIAL","STALE","REVOKED");
    private UsageSummaryValidation() {}
    static void validate(Map<String,Object> response,Map<String,Object> request) {
        try {check(response,request);}
        catch(AiServiceException e) {throw e;}
        catch(RuntimeException e) {throw new AiServiceException("AI_BAD_RESPONSE",e);}
    }
    private static void check(Map<String,Object> body,Map<String,Object> request) {
        require("ai-api-v1".equals(body.get("schema_version")) && Objects.equals(request.get("request_id"),body.get("request_id")));
        require("usage-v1".equals(body.get("analyzer_version")) && body.get("policy_version")==null);
        var window=object(body.get("window"));
        for(String key:List.of("start","end","time_zone")) require(Objects.equals(String.valueOf(request.get(key)),window.get(key)));
        long days=ChronoUnit.DAYS.between(LocalDate.parse(window.get("start").toString()),LocalDate.parse(window.get("end").toString()))+1;
        require(days>=1 && days<=366);
        whole(body.get("duplicates_ignored"));whole(body.get("outside_window_ignored"));
        var wanted=new HashSet<>(strings(request.get("service_ids")));
        Map<String,Map<String,Map<String,Object>>> scope=new HashMap<>();
        for(Object value:list(request.get("devices"))) {
            var d=object(value);String service=text(d.get("service_id"));String device=text(d.get("device_id"));
            scope.computeIfAbsent(service,k->new HashMap<>()).put(device,d);
        }
        Set<String> seen=new HashSet<>();
        for(Object value:list(body.get("services"))) {
            var s=object(value);String id=text(s.get("service_id"));
            require(wanted.contains(id) && seen.add(id));coverage(s.get("coverage_state"));strings(s.get("limitations"));
            strings(s.get("evidence_event_ids"));ratio(s.get("full_day_ratio"),true);
            Set<String> devices=new HashSet<>();
            long observedTotal=0,maxDeviceTotal=0;int contributors=0;
            for(Object deviceValue:list(s.get("devices"))) {
                var d=object(deviceValue);String device=text(d.get("device_id"));
                require(scope.getOrDefault(id,Map.of()).containsKey(device) && devices.add(device));
                var expected=scope.get(id).get(device);
                require("ANDROID_USAGE_STATS".equals(d.get("source")) && Objects.equals(expected.get("time_zone"),d.get("time_zone")));
                require(d.get("time_zone_matches_window") instanceof Boolean);
                require(d.get("time_zone_matches_window").equals(Objects.equals(d.get("time_zone"),window.get("time_zone"))));
                coverage(d.get("coverage_state"));require(whole(d.get("window_days"))==days);
                long observed=bounded(d.get("observed_days"),days),full=bounded(d.get("full_days"),observed),partial=bounded(d.get("partial_days"),observed);
                require(full+partial==observed);
                long missing=bounded(d.get("missing_days"),days),notMonitored=bounded(d.get("not_monitored_days"),days);
                require(observed+missing+notMonitored==days);
                long zero=bounded(d.get("verified_zero_days"),full),partialZero=bounded(d.get("partial_zero_days"),partial);
                Long active=nullableWhole(d.get("active_days"));require(active==null || active<=observed);
                require(zero+partialZero+(active==null?0:active)<=observed);
                Long seconds=nullableWhole(d.get("observed_seconds_total"));
                require(observed==0 ? seconds==null : seconds!=null && seconds<=observed*86400);
                if(seconds!=null) {contributors++;observedTotal+=seconds;maxDeviceTotal=Math.max(maxDeviceTotal,seconds);}
                strings(d.get("evidence_event_ids"));ratio(d.get("observed_day_ratio"),false);ratio(d.get("full_day_ratio"),false);
            }
            require(devices.equals(scope.getOrDefault(id,Map.of()).keySet()));
            var cross=object(s.get("cross_device"));require(cross.get("total_is_exact") instanceof Boolean);
            Long exact=nullableWhole(cross.get("exact_seconds")),lower=nullableWhole(cross.get("lower_bound_seconds")),upper=nullableWhole(cross.get("upper_bound_seconds"));
            require((lower==null)==(upper==null));require(lower==null || lower<=upper);
            if(Boolean.TRUE.equals(cross.get("total_is_exact"))) require(exact!=null && exact.equals(lower) && exact.equals(upper));
            else require(exact==null);
            if(contributors==0) require(lower==null && exact==null);
            else {
                require(lower!=null && lower>=maxDeviceTotal && upper<=observedTotal);
                if(contributors==1) require(lower==observedTotal && upper==observedTotal);
            }
            text(cross.get("assumption"));text(cross.get("overlap_status"));
            for(Object gap:list(s.get("coverage_gaps"))) {
                var g=object(gap);LocalDate start=LocalDate.parse(text(g.get("start"))),end=LocalDate.parse(text(g.get("end")));
                require(!start.isAfter(end) && !start.isBefore(LocalDate.parse(window.get("start").toString())) && !end.isAfter(LocalDate.parse(window.get("end").toString())));
            }
        }
        require(seen.equals(wanted));
    }
    private static void coverage(Object value) {require(value instanceof String && COVERAGE.contains(value));}
    private static long bounded(Object value,long max) {long n=whole(value);require(n<=max);return n;}
    private static long whole(Object value) {require(value instanceof Integer || value instanceof Long);long n=((Number)value).longValue();require(n>=0);return n;}
    private static Long nullableWhole(Object value) {return value==null?null:whole(value);}
    private static void ratio(Object value,boolean nullable) {
        if(value==null && nullable) return;
        var r=object(value);long n=whole(r.get("numerator")),d=whole(r.get("denominator"));require(d>0 && n<=d);
    }
    private static String text(Object value) {require(value instanceof String && !((String)value).isBlank() && ((String)value).length()<=4000);return (String)value;}
    private static List<?> list(Object value) {require(value instanceof List<?>);return (List<?>)value;}
    private static List<String> strings(Object value) {return list(value).stream().map(UsageSummaryValidation::text).toList();}
    @SuppressWarnings("unchecked") private static Map<String,Object> object(Object value) {require(value instanceof Map<?,?>);return (Map<String,Object>)value;}
    private static void require(boolean valid) {if(!valid) throw new AiServiceException("AI_BAD_RESPONSE");}
}
