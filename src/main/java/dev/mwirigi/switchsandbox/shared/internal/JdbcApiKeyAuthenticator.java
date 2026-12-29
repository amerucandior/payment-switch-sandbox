package dev.mwirigi.switchsandbox.shared.internal;

import dev.mwirigi.switchsandbox.shared.ActorRole;
import dev.mwirigi.switchsandbox.shared.ApiKeyAuthFilter;
import dev.mwirigi.switchsandbox.shared.AuthenticatedPrincipal;
import dev.mwirigi.switchsandbox.shared.Sha256Util;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

@Component
class JdbcApiKeyAuthenticator implements ApiKeyAuthFilter.ApiKeyAuthenticator {

    private final JdbcClient jdbc;

    JdbcApiKeyAuthenticator(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<AuthenticatedPrincipal> authenticate(String rawApiKey) {
        String hash = Sha256Util.sha256Hex(rawApiKey);
        return jdbc.sql("""
                SELECT ak.id, ak.merchant_id, ak.role
                FROM api_keys ak
                LEFT JOIN merchants m ON m.id = ak.merchant_id
                WHERE ak.key_sha256 = :hash
                  AND ak.active = TRUE
                  AND (ak.merchant_id IS NULL OR m.status = 'ACTIVE')
                """)
                .param("hash", hash)
                .query((rs, rowNum) -> new AuthenticatedPrincipal(
                        rs.getObject("id", UUID.class),
                        rs.getObject("merchant_id", UUID.class),
                        ActorRole.valueOf(rs.getString("role"))
                ))
                .optional();
    }
}
