package com.fortis.usage;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.Set;
import java.util.stream.Collectors;

/** Intersection of Java time zones and the Python analyzer's pinned IANA names/format. */
final class UsageTimeZones {
    private static final Set<String> NAMES=load();
    private UsageTimeZones() {}
    private static Set<String> load() {
        var input=UsageTimeZones.class.getResourceAsStream("/usage/time-zones.txt");
        if(input==null) throw new IllegalStateException("Missing usage time zone contract.");
        try(var reader=new BufferedReader(new InputStreamReader(input,StandardCharsets.UTF_8))) {
            return reader.lines().filter(s->!s.startsWith("#") && ZoneId.getAvailableZoneIds().contains(s))
                    .collect(Collectors.toUnmodifiableSet());
        } catch(java.io.IOException e) {throw new IllegalStateException("Could not read usage time zone contract.",e);}
    }
    static boolean valid(String zone) {return NAMES.contains(zone);}
}
