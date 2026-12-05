package com.fortis.identity;

import java.time.ZoneId;
import java.util.Currency;
import java.util.IllformedLocaleException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.json.JsonMapper;

@Service
public class ProfileService {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public ProfileService(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public record Profile(UUID id, String email, String locale, String timezone, String defaultCurrency,
            List<String> declaredInterests, String context, String preferenceVersion) {
    }

    public record Preferences(
            @NotBlank @Size(max = 64) String preferenceVersion,
            @NotNull @Size(max = 50) List<@NotBlank @Size(max = 100) String> declaredInterests,
            @Size(max = 2000) String context,
            @Size(max = 64) String locale,
            @Size(max = 64) String timezone,
            @Pattern(regexp = "[A-Z]{3}") String defaultCurrency) {
    }

    public Profile get(UUID userId) {
        return jdbc.sql("""
                SELECT u.id, u.email, u.locale, u.timezone, u.default_currency,
                       COALESCE(p.declared_interests, '[]'::jsonb)::text AS interests,
                       p.context_json ->> 'notes' AS notes,
                       COALESCE(p.preference_version, 'initial') AS preference_version
                  FROM users u
                  LEFT JOIN user_preferences p ON p.user_id = u.id
                 WHERE u.id = :id AND u.deleted_at IS NULL
                """).param("id", userId)
                .query((rs, row) -> new Profile(rs.getObject("id", UUID.class), rs.getString("email"),
                        rs.getString("locale"), rs.getString("timezone"), rs.getString("default_currency"),
                        List.of(json.readValue(rs.getString("interests"), String[].class)),
                        rs.getString("notes"), rs.getString("preference_version")))
                .optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Profile unavailable"));
    }

    @Transactional
    public Profile save(UUID userId, Preferences preferences) {
        String locale = canonicalLocale(preferences.locale());
        String timezone = preferences.timezone();
        if (timezone != null && !ZoneId.getAvailableZoneIds().contains(timezone)) {
            throw invalid("timezone must be an IANA time zone");
        }
        String currency = preferences.defaultCurrency();
        if (currency != null) {
            try {
                Currency.getInstance(currency);
            } catch (IllegalArgumentException ex) {
                throw invalid("defaultCurrency must be an ISO 4217 currency");
            }
        }
        var interests = preferences.declaredInterests().stream().map(String::strip).distinct().toList();
        if (interests.stream().anyMatch(String::isEmpty)) {
            throw invalid("declaredInterests must contain non-blank values");
        }

        // Serialize profile writers before reading the version and settings that they will update.
        jdbc.sql("SELECT id FROM users WHERE id = :id AND deleted_at IS NULL FOR UPDATE")
                .param("id", userId).query(UUID.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Profile unavailable"));
        Profile current = get(userId);
        if (!current.preferenceVersion().equals(preferences.preferenceVersion())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Profile changed. Reload before saving.");
        }

        String nextLocale = locale == null ? current.locale() : locale;
        String nextZone = timezone == null ? current.timezone() : timezone;
        String nextCurrency = currency == null ? current.defaultCurrency() : currency;
        String context = preferences.context();
        if (nextLocale.equals(current.locale()) && nextZone.equals(current.timezone())
                && nextCurrency.equals(current.defaultCurrency()) && interests.equals(current.declaredInterests())
                && Objects.equals(context, current.context())) {
            return current;
        }

        jdbc.sql("""
                UPDATE users SET locale = :locale, timezone = :zone, default_currency = :currency
                WHERE id = :id
                """).param("id", userId).param("locale", nextLocale).param("zone", nextZone)
                .param("currency", nextCurrency).update();
        jdbc.sql("""
                INSERT INTO user_preferences (user_id, declared_interests, context_json, preference_version)
                VALUES (:id, CAST(:interests AS jsonb), CAST(:context AS jsonb), :version)
                ON CONFLICT (user_id) DO UPDATE
                   SET declared_interests = EXCLUDED.declared_interests,
                       context_json = EXCLUDED.context_json,
                       preference_version = EXCLUDED.preference_version,
                       updated_at = now()
                """).param("id", userId).param("interests", json.writeValueAsString(interests))
                .param("context", json.writeValueAsString(context == null ? Map.of() : Map.of("notes", context)))
                .param("version", UUID.randomUUID().toString()).update();
        return get(userId);
    }

    private static String canonicalLocale(String locale) {
        if (locale == null) {
            return null;
        }
        try {
            Locale value = new Locale.Builder().setLanguageTag(locale).build();
            if (!value.getLanguage().isEmpty()) {
                return value.toLanguageTag();
            }
        } catch (IllformedLocaleException ex) {
            throw invalid("locale must be a BCP 47 language tag");
        }
        throw invalid("locale must include a language");
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
