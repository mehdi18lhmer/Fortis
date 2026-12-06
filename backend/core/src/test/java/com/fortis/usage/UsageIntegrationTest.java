package com.fortis.usage;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;
import com.jayway.jsonpath.JsonPath;

@IntegrationTest
class UsageIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired com.fortis.chat.ChatTools tools;
    @org.springframework.test.context.bean.override.mockito.MockitoBean UsageClient client;
    UUID user;
    UUID sub;
    UUID consent;
    LocalDate day = LocalDate.now(java.time.ZoneOffset.UTC).minusDays(1);

    @BeforeEach void setup() {
        user = TestUsers.create(jdbc);
        UUID merchant = jdbc.sql("INSERT INTO merchants(normalized_name) VALUES (:n) RETURNING id")
                .param("n", "Usage test " + UUID.randomUUID()).query(UUID.class).single();
        sub = jdbc.sql("INSERT INTO subscriptions(user_id, merchant_id) VALUES (:u,:m) RETURNING id")
                .param("u",user).param("m",merchant).query(UUID.class).single();
        consent = jdbc.sql("INSERT INTO consents(user_id,source_type,purpose,policy_version) VALUES (:u,'ANDROID_USAGE','USAGE_MONITORING','consent-v1-draft') RETURNING id")
                .param("u",user).query(UUID.class).single();
    }
    String registration(UUID subscription) {
        return """
                {"platform":"ANDROID","timeZone":"UTC","monitoringStartedOn":"%s",
                 "apps":[{"serviceId":"com.synthetic.music","subscriptionId":"%s"}]}
                """.formatted(day,subscription);
    }
    String register() throws Exception {
        return mvc.perform(post("/v1/devices/register").with(TestUsers.as(user)).contentType(MediaType.APPLICATION_JSON)
                .content(registration(sub))).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    }
    String batch(String device, String event, int seconds) {
        return """
                {"deviceId":"%s","events":[{"eventId":"%s","serviceId":"com.synthetic.music",
                "day":"%s","observedSeconds":%d,"dayCoverage":"FULL_DAY"}]}
                """.formatted(device,event,day,seconds);
    }
    @Test void summariesAndForiUseOnlyOwnedSubscriptionData() throws Exception {
        mvc.perform(get("/v1/subscriptions/"+sub+"/usage").with(TestUsers.as(user)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.coverage").value("NONE_CONNECTED"))
                .andExpect(jsonPath("$.monitoringEnabled").value(false));
        verifyNoInteractions(client);
        String registration=register();
        String device=JsonPath.read(registration,"$.deviceId"), token=JsonPath.read(registration,"$.deviceToken");
        mvc.perform(post("/v1/usage/daily").with(TestUsers.as(user)).header("X-Fortis-Device-Token",token)
                .contentType(MediaType.APPLICATION_JSON).content(batch(device,"summary-zero",0))).andExpect(status().isOk());
        when(client.summarize(any())).thenAnswer(call->{
            java.util.Map<String,Object> payload=call.getArgument(0);
            assertThat(payload.get("time_zone")).isEqualTo("UTC");
            var rows=(java.util.List<java.util.Map<String,Object>>)payload.get("rows");
            assertThat(rows).hasSize(1);
            assertThat(rows.getFirst().get("observed_seconds")).isEqualTo(0);
            assertThat(rows.getFirst().get("day")).isEqualTo(day);
            assertThat(payload.toString()).doesNotContain(token);
            return java.util.Map.of("services",java.util.List.of(java.util.Map.of("service_id","com.synthetic.music","coverage_state","PARTIAL")));
        });
        mvc.perform(get("/v1/subscriptions/"+sub+"/usage").with(TestUsers.as(user)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.monitoringEnabled").value(true))
                .andExpect(jsonPath("$.services[0].service_id").value("com.synthetic.music"));
        assertThat(tools.run(user,"get_usage_summary",java.util.Map.of("subscription_id",sub.toString())))
                .containsKey("services");
        assertThat(tools.run(user,"get_usage_summary",java.util.Map.of())).containsKey("selections");
        assertThat(tools.run(TestUsers.create(jdbc),"get_usage_summary",java.util.Map.of()))
                .containsEntry("coverage","NONE_CONNECTED");
        assertThat(tools.run(TestUsers.create(jdbc),"get_usage_summary",java.util.Map.of("subscription_id",sub.toString())))
                .containsEntry("error","NOT_FOUND");
        assertThat(tools.run(user,"get_usage_summary",java.util.Map.of("subscription_id","invalid")))
                .containsEntry("error","INVALID_SUBSCRIPTION_ID");
        mvc.perform(get("/v1/subscriptions/"+sub+"/usage").with(TestUsers.as(TestUsers.create(jdbc))))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/v1/consents/"+consent).with(TestUsers.as(user))).andExpect(status().isNoContent());
        mvc.perform(get("/v1/subscriptions/"+sub+"/usage").with(TestUsers.as(user)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.monitoringEnabled").value(false));
    }
    @Test void aBadBatchRollsBackAllRowsAndCredentialsCannotCrossUsers() throws Exception {
        String r=register(), device=JsonPath.read(r,"$.deviceId"), token=JsonPath.read(r,"$.deviceToken");
        String first=batch(device,"atomic-first",10);
        String row=first.substring(first.indexOf("[{" )+1,first.lastIndexOf(']')).strip();
        String atomic="{\"deviceId\":\""+device+"\",\"events\":["+row+","+row.replace("atomic-first","atomic-conflict").replace("10,","11,")+"]}";
        mvc.perform(post("/v1/usage/daily").with(TestUsers.as(user)).header("X-Fortis-Device-Token",token)
                .contentType(MediaType.APPLICATION_JSON).content(atomic)).andExpect(status().isConflict());
        assertThat(jdbc.sql("SELECT count(*) FROM usage_daily WHERE user_id=:u").param("u",user).query(Integer.class).single()).isZero();
        UUID other=TestUsers.create(jdbc);
        mvc.perform(post("/v1/usage/daily").with(TestUsers.as(other)).header("X-Fortis-Device-Token",token)
                .contentType(MediaType.APPLICATION_JSON).content(first)).andExpect(status().isUnauthorized());
        mvc.perform(post("/v1/usage/daily").with(TestUsers.as(user))
                .contentType(MediaType.APPLICATION_JSON).content(first)).andExpect(status().isUnauthorized());
        mvc.perform(delete("/v1/devices/"+device).with(TestUsers.as(other))).andExpect(status().isNotFound());
    }
    @Test void javaOnlyTimeZonesAreRejected() throws Exception {
        for(String zone:java.util.List.of("GMT","SystemV/AST4")) {
            mvc.perform(post("/v1/devices/register").with(TestUsers.as(user)).contentType(MediaType.APPLICATION_JSON)
                    .content(registration(sub).replace("UTC",zone))).andExpect(status().isBadRequest());
        }
    }
    @Test void fractionsNeverBecomeMeasuredZero() throws Exception {
        String r=register(),device=JsonPath.read(r,"$.deviceId"),token=JsonPath.read(r,"$.deviceToken");
        for(String seconds:java.util.List.of("0.9","-0.9","true","\"0\"")) {
            mvc.perform(post("/v1/usage/daily").with(TestUsers.as(user)).header("X-Fortis-Device-Token",token)
                    .contentType(MediaType.APPLICATION_JSON).content(batch(device,"fraction",0).replace("observedSeconds\":0", "observedSeconds\":"+seconds)))
                    .andExpect(status().isBadRequest());
        }
        assertThat(jdbc.sql("SELECT count(*) FROM usage_daily WHERE user_id=:u").param("u",user).query(Integer.class).single()).isZero();
    }
    @Test void scopedConsentAndSchemaValidationAreEnforced() throws Exception {
        jdbc.sql("UPDATE consents SET scope_json='{\"apps\":[\"com.other.app\"]}'::jsonb WHERE id=:id")
                .param("id",consent).update();
        mvc.perform(post("/v1/devices/register").with(TestUsers.as(user)).contentType(MediaType.APPLICATION_JSON)
                .content(registration(sub))).andExpect(status().isForbidden());
        jdbc.sql("UPDATE consents SET scope_json='{}'::jsonb WHERE id=:id").param("id",consent).update();
        mvc.perform(post("/v1/devices/register").with(TestUsers.as(user)).contentType(MediaType.APPLICATION_JSON)
                .content(registration(sub).replace("UTC","+01:00"))).andExpect(status().isBadRequest());
        mvc.perform(post("/v1/devices/register").with(TestUsers.as(user)).contentType(MediaType.APPLICATION_JSON)
                .content(registration(sub).replace("ANDROID","IOS"))).andExpect(status().isBadRequest());
        String r=register(), device=JsonPath.read(r,"$.deviceId"), token=JsonPath.read(r,"$.deviceToken");
        mvc.perform(post("/v1/usage/daily").with(TestUsers.as(user)).header("X-Fortis-Device-Token",token)
                .contentType(MediaType.APPLICATION_JSON).content(batch(device,"too-much",86401))).andExpect(status().isBadRequest());
        String exported=mvc.perform(get("/v1/privacy/export").with(TestUsers.as(user))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(exported).contains("deviceUsageApps","com.synthetic.music").doesNotContain(token,"usage_token_hash");
    }
    @Test void twoSelectedAppsCanBelongToOneOwnedSubscription() throws Exception {
        String body=registration(sub).replace("}]", "},{\"serviceId\":\"com.synthetic.video\",\"subscriptionId\":\""+sub+"\"}]");
        String registered=mvc.perform(post("/v1/devices/register").with(TestUsers.as(user))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String device=JsonPath.read(registered,"$.deviceId"), token=JsonPath.read(registered,"$.deviceToken");
        mvc.perform(post("/v1/usage/daily").with(TestUsers.as(user)).header("X-Fortis-Device-Token",token)
                .contentType(MediaType.APPLICATION_JSON).content(batch(device,"music-app",10))).andExpect(status().isOk());
        mvc.perform(post("/v1/usage/daily").with(TestUsers.as(user)).header("X-Fortis-Device-Token",token)
                .contentType(MediaType.APPLICATION_JSON).content(batch(device,"video-app",20).replace("com.synthetic.music","com.synthetic.video")))
                .andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT count(*) FROM usage_daily WHERE user_id=:u AND subscription_id=:s")
                .param("u",user).param("s",sub).query(Integer.class).single()).isEqualTo(2);
        when(client.summarize(any())).thenAnswer(call->{
            java.util.Map<String,Object> payload=call.getArgument(0);
            assertThat((java.util.List<?>)payload.get("service_ids")).hasSize(2);
            assertThat((java.util.List<?>)payload.get("rows")).hasSize(2);
            return java.util.Map.of("services",java.util.List.of());
        });
        mvc.perform(get("/v1/subscriptions/"+sub+"/usage").with(TestUsers.as(user)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.selections.length()").value(2));
        mvc.perform(post("/v1/devices/register").with(TestUsers.as(user)).contentType(MediaType.APPLICATION_JSON)
                .content(body.replace("com.synthetic.video","com.synthetic.music"))).andExpect(status().isBadRequest());
    }
    @Test void malformedAnalyzerResponseIsA503AtThePublicEndpoint() throws Exception {
        register();
        var request=new java.util.concurrent.atomic.AtomicReference<java.util.Map<String,Object>>();
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/usage/summarize",exchange->{
            exchange.getRequestBody().readAllBytes();
            String invalid="{\"schema_version\":\"ai-api-v1\",\"request_id\":\""+request.get().get("request_id")+"\",\"services\":[{\"service_id\":\"com.synthetic.music\"}]}";
            byte[] bytes=invalid.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type","application/json");
            exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);exchange.close();
        });
        server.start();
        try {
            var realClient=new HttpUsageClient("http://localhost:"+server.getAddress().getPort(),"test-usage",java.time.Duration.ofSeconds(5));
            when(client.summarize(any())).thenAnswer(call->{request.set(call.getArgument(0));return realClient.summarize(request.get());});
            mvc.perform(get("/v1/subscriptions/"+sub+"/usage").with(TestUsers.as(user)))
                    .andExpect(status().isServiceUnavailable());
        } finally {server.stop(0);}
    }
    @Test void selectedAppsAreOwnedAndRegistrationRequiresConsent() throws Exception {
        mvc.perform(post("/v1/devices/register").with(TestUsers.as(TestUsers.create(jdbc)))
                .contentType(MediaType.APPLICATION_JSON).content(registration(sub))).andExpect(status().isForbidden());
        mvc.perform(post("/v1/devices/register").with(TestUsers.as(user)).contentType(MediaType.APPLICATION_JSON)
                .content(registration(UUID.randomUUID()))).andExpect(status().isNotFound());
        String body=register();
        assertThat((String)JsonPath.read(body,"$.deviceToken")).hasSize(43);
        mvc.perform(get("/v1/devices").with(TestUsers.as(user))).andExpect(status().isOk())
                .andExpect(jsonPath("$.devices.length()").value(1)).andExpect(jsonPath("$.devices[0].deviceToken").doesNotExist());
        assertThat(jdbc.sql("SELECT count(*) FROM devices WHERE user_id=:u AND public_key IS NOT NULL").param("u",user).query(Integer.class).single()).isZero();
    }
    @Test void publicSummaryDependencyFailureIsRetryable() throws Exception {
        register();
        when(client.summarize(any())).thenThrow(new com.fortis.common.ai.AiServiceException("AI_UNREACHABLE"));
        mvc.perform(get("/v1/subscriptions/"+sub+"/usage").with(TestUsers.as(user)))
                .andExpect(status().isServiceUnavailable());
        assertThat(tools.run(user,"get_usage_summary",java.util.Map.of("subscription_id",sub.toString())))
                .containsEntry("error","USAGE_UNAVAILABLE");
    }
    @Test void recentConnectionLimitKeepsRevokedHistoryWithinTheSummaryContract() throws Exception {
        String r=register(), device=JsonPath.read(r,"$.deviceId");
        jdbc.sql("""
                INSERT INTO devices(user_id,platform,usage_token_hash,usage_time_zone,monitoring_started_on,revoked_at)
                SELECT :u,'ANDROID',decode(repeat('ab',32),'hex'),'UTC',:day,now() FROM generate_series(1,19)
                """).param("u",user).param("day",day).update();
        mvc.perform(delete("/v1/devices/"+device).with(TestUsers.as(user))).andExpect(status().isNoContent());
        mvc.perform(post("/v1/devices/register").with(TestUsers.as(user)).contentType(MediaType.APPLICATION_JSON)
                .content(registration(sub))).andExpect(status().isConflict());
        jdbc.sql("UPDATE devices SET revoked_at=now()-interval '33 days', created_at=now()-interval '34 days' WHERE user_id=:u")
                .param("u",user).update();
        register();
        when(client.summarize(any())).thenAnswer(call->{
            java.util.Map<String,Object> payload=call.getArgument(0);
            assertThat((java.util.List<?>)payload.get("devices")).hasSize(1);
            return java.util.Map.of("services",java.util.List.of());
        });
        mvc.perform(get("/v1/subscriptions/"+sub+"/usage").with(TestUsers.as(user))).andExpect(status().isOk());
    }
    @Test void uploadsAreAtomicIdempotentAndDeviceScoped() throws Exception {
        String device=JsonPath.read(register(),"$.deviceId");
        // Retrieve the credential from another registration result, never from a listing.
        String registration=register();
        String own=JsonPath.read(registration,"$.deviceId"), token=JsonPath.read(registration,"$.deviceToken");
        mvc.perform(post("/v1/usage/daily").with(TestUsers.as(user)).header("X-Fortis-Device-Token",token)
                .contentType(MediaType.APPLICATION_JSON).content(batch(device,"wrong-device",0))).andExpect(status().isUnauthorized());
        String body=batch(own,"zero-event",0);
        mvc.perform(post("/v1/usage/daily").with(TestUsers.as(user)).header("X-Fortis-Device-Token",token)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk()).andExpect(jsonPath("$.accepted").value(1));
        mvc.perform(post("/v1/usage/daily").with(TestUsers.as(user)).header("X-Fortis-Device-Token",token)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk()).andExpect(jsonPath("$.duplicates").value(1));
        mvc.perform(post("/v1/usage/daily").with(TestUsers.as(user)).header("X-Fortis-Device-Token",token)
                .contentType(MediaType.APPLICATION_JSON).content(batch(own,"zero-event",30))).andExpect(status().isConflict());
        mvc.perform(post("/v1/usage/daily").with(TestUsers.as(user)).header("X-Fortis-Device-Token",token)
                .contentType(MediaType.APPLICATION_JSON).content(batch(own,"new-event",0))).andExpect(status().isConflict());
        assertThat(jdbc.sql("SELECT observed_seconds FROM usage_daily WHERE user_id=:u").param("u",user).query(Integer.class).single()).isZero();
        mvc.perform(delete("/v1/devices/"+own).with(TestUsers.as(user))).andExpect(status().isNoContent());
        mvc.perform(post("/v1/usage/daily").with(TestUsers.as(user)).header("X-Fortis-Device-Token",token)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
    }
    @Test void revocationAndInvalidDatesStopIntake() throws Exception {
        String r=register(), device=JsonPath.read(r,"$.deviceId"), token=JsonPath.read(r,"$.deviceToken");
        mvc.perform(post("/v1/usage/daily").with(TestUsers.as(user)).header("X-Fortis-Device-Token",token)
                .contentType(MediaType.APPLICATION_JSON).content(batch(device,"future",0).replace(day.toString(),day.plusDays(2).toString())))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/v1/usage/daily").with(TestUsers.as(user)).header("X-Fortis-Device-Token",token)
                .contentType(MediaType.APPLICATION_JSON).content(batch(device,"unselected",1).replace("com.synthetic.music","com.unselected.app")))
                .andExpect(status().isBadRequest());
        mvc.perform(delete("/v1/consents/"+consent).with(TestUsers.as(user))).andExpect(status().isNoContent());
        mvc.perform(post("/v1/usage/daily").with(TestUsers.as(user)).header("X-Fortis-Device-Token",token)
                .contentType(MediaType.APPLICATION_JSON).content(batch(device,"revoked",0))).andExpect(status().isForbidden());
        assertThat(jdbc.sql("SELECT count(*) FROM usage_daily WHERE user_id=:u").param("u",user).query(Integer.class).single()).isZero();
    }
}
