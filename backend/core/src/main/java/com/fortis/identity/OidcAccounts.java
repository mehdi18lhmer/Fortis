package com.fortis.identity;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.json.JsonMapper;

@Service
public class OidcAccounts {

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final ProfileService profiles;

    public OidcAccounts(JdbcClient jdbc, JsonMapper json, ProfileService profiles) {
        this.jdbc = jdbc;
        this.json = json;
        this.profiles = profiles;
    }

    @Transactional
    public ProfileService.Profile open(Jwt token) {
        String ref = identityRef(token);
        jdbc.sql("""
                INSERT INTO users (identity_ref) VALUES (:ref)
                ON CONFLICT (identity_ref) DO NOTHING
                """).param("ref", ref).update();
        UUID id = requireActive(token);
        jdbc.sql("""
                INSERT INTO user_preferences (user_id, preference_version)
                VALUES (:id, :version)
                ON CONFLICT (user_id) DO NOTHING
                """).param("id", id).param("version", UUID.randomUUID().toString()).update();
        return profiles.get(id);
    }

    public UUID requireActive(Jwt token) {
        return jdbc.sql("""
                SELECT id FROM users WHERE identity_ref = :ref AND deleted_at IS NULL
                """).param("ref", identityRef(token)).query(UUID.class).optional()
                .orElseThrow(() -> new AuthenticationCredentialsNotFoundException("No active Fortis account"));
    }

    private String identityRef(Jwt token) {
        return "oidc:" + json.writeValueAsString(new String[] {
                token.getClaimAsString("iss"), token.getSubject()
        });
    }
}
