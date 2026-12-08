package com.fortis.analysis;

import static com.fortis.analysis.AnalysisFixtures.response;
import static com.fortis.analysis.AnalysisFixtures.subscription;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.fortis.subscriptions.Overlaps;
import com.fortis.subscriptions.ServiceCategories;
import com.fortis.subscriptions.SubscriptionQueryRepository;
import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;

/**
 * STEP C of the analysis on real PostgreSQL: two services doing the same job give ONE in-app notice, which the
 * next daily run does not repeat, and only for the user who has them.
 */
@IntegrationTest
class OverlapNotificationIntegrationTest {

    private static final ZoneId ZONE = ZoneId.of("Africa/Casablanca");
    private static final LocalDate AS_OF = LocalDate.parse("2026-12-18");

    @MockitoBean
    private AnalysisClient client;

    @MockitoBean
    private ValueClient valueClient;

    @Autowired
    private AnalysisService analysis;

    @Autowired
    private SubscriptionQueryRepository queries;

    @Autowired
    private JdbcClient jdbc;

    private UUID user;

    @BeforeEach
    void setUp() {
        jdbc.sql("UPDATE outbox_events SET processed_at = now() WHERE processed_at IS NULL").update();
        user = TestUsers.create(jdbc);
        doAnswer(call -> AnalysisFixtures.valueResponse(call.getArgument(0), "INSUFFICIENT_EVIDENCE"))
                .when(valueClient).assess(any());
        doAnswer(call -> response(call.getArgument(0), List.of(), List.of())).when(client).run(any());
    }

    /** A subscription of a named service (the shared fixture uses random names, which have no category). */
    private UUID subscriptionOf(UUID owner, String merchantName) {
        UUID sub = subscription(jdbc, owner, AnalysisFixtures.RENEWAL, "STATED_ON_EVIDENCE");
        UUID merchant = jdbc.sql("""
                        INSERT INTO merchants (normalized_name) VALUES (:n)
                        ON CONFLICT (normalized_name) DO UPDATE SET normalized_name = EXCLUDED.normalized_name
                        RETURNING id""")
                .param("n", merchantName).query(UUID.class).single();
        jdbc.sql("UPDATE subscriptions SET merchant_id = :m WHERE id = :s").param("m", merchant).param("s", sub).update();
        return sub;
    }

    private List<Map<String, Object>> notices(UUID owner) {
        return jdbc.sql("""
                        SELECT type, delivery_status, payload->>'title' AS title, payload->>'body' AS body,
                               payload->>'kind' AS kind, payload->>'category' AS category,
                               payload->>'mappingVersion' AS mapping
                          FROM notifications WHERE user_id = :u AND dedup_key LIKE 'overlap:%'""")
                .param("u", owner).query().listOfRows();
    }

    @Test
    void twoMusicServicesGiveOneInAppNoticeThatIsNeverRepeated() {
        subscriptionOf(user, "Spotify");
        subscriptionOf(user, "Deezer");
        subscriptionOf(user, "Canva"); // not in the category list: never part of an overlap

        analysis.run(user, "analysis:overlap-1", AS_OF, ZONE);

        assertThat(notices(user)).singleElement().satisfies(n -> {
            assertThat(n).containsEntry("type", "POTENTIAL_DUPLICATE")
                    .containsEntry("delivery_status", "SUPPRESSED") // in the app's inbox, never pushed
                    .containsEntry("title", "Possible overlap")
                    .containsEntry("kind", Overlaps.SAME_JOB)
                    .containsEntry("category", ServiceCategories.MUSIC_STREAMING)
                    .containsEntry("mapping", ServiceCategories.VERSION);
            assertThat((String) n.get("body"))
                    .isEqualTo("Deezer and Spotify both do music streaming. Together: 220.00 MAD a month. Open Fortis to review them.");
        });

        analysis.run(user, "analysis:overlap-2", AS_OF.plusDays(1), ZONE); // the next daily run
        assertThat(notices(user)).hasSize(1);
    }

    @Test
    void aThirdServiceInTheGroupIsANewNotice() {
        subscriptionOf(user, "Spotify");
        subscriptionOf(user, "Deezer");
        analysis.run(user, "analysis:overlap-3", AS_OF, ZONE);

        subscriptionOf(user, "Anghami");
        analysis.run(user, "analysis:overlap-4", AS_OF.plusDays(1), ZONE);

        assertThat(notices(user)).extracting(n -> (String) n.get("body"))
                .anySatisfy(body -> assertThat(body).startsWith("Anghami, Deezer and Spotify all do music streaming."));
        assertThat(notices(user)).hasSize(2);
    }

    @Test
    void anotherUsersSubscriptionsNeverMakeAnOverlap() {
        UUID other = TestUsers.create(jdbc);
        subscriptionOf(user, "Netflix");
        subscriptionOf(other, "Disney+");

        analysis.run(user, "analysis:overlap-5", AS_OF, ZONE);

        assertThat(notices(user)).isEmpty();
        assertThat(Overlaps.find(queries.findAll(user, AS_OF))).isEmpty();
    }

    @Test
    void theEndpointDataShowsTheGroupWithItsCostTogether() {
        subscriptionOf(user, "Netflix");
        subscriptionOf(user, "Disney+");
        analysis.run(user, "analysis:overlap-6", AS_OF, ZONE); // stores the monthly equivalents

        assertThat(Overlaps.find(queries.findAll(user, AS_OF))).singleElement().satisfies(o -> {
            assertThat(o.category()).isEqualTo(ServiceCategories.VIDEO_STREAMING);
            assertThat(o.monthlyTotals()).containsExactly(Map.of("currency", "MAD", "monthly", "220.00"));
            assertThat(o.totalComplete()).isTrue();
        });
    }
}
