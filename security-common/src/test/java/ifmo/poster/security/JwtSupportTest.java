package ifmo.poster.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.jwk.RSAKey;
import ifmo.poster.contracts.enums.Role;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;

class JwtSupportTest {

    @Test
    void encodesAndDecodesRsaJwtWithClaims() throws Exception {
        RSAKey rsaKey = JwtSupport.generateRsaKey("test-kid");
        AuthenticatedUser actor = new AuthenticatedUser(7L, "alice", Role.ADMIN);

        String token = JwtSupport.encode(rsaKey, actor, Duration.ofMinutes(10));
        Jwt decoded = JwtSupport.decoder(rsaKey.toRSAPublicKey()).decode(token).block();

        assertThat(decoded).isNotNull();
        assertThat(decoded.getHeaders().get("kid")).isEqualTo("test-kid");
        AuthenticatedUser parsed = JwtSupport.authenticatedUser(decoded);
        assertThat(parsed).isEqualTo(actor);
        assertThat(parsed.canViewAllEvents()).isTrue();
    }

    @Test
    void rejectsJwtWithMissingOrUnknownRoleAsInvalidBearerToken() {
        Jwt missingRole = jwt(Map.of("sub", "alice", "userId", 1L));
        assertThatThrownBy(() -> JwtSupport.authenticatedUser(missingRole))
                .isInstanceOf(InvalidBearerTokenException.class);

        Jwt invalidRole = jwt(Map.of("sub", "alice", "userId", 1L, "role", "HACKER"));
        assertThatThrownBy(() -> JwtSupport.authenticatedUser(invalidRole))
                .isInstanceOf(InvalidBearerTokenException.class);

        Jwt missingUserId = jwt(Map.of("sub", "alice", "role", "USER"));
        assertThatThrownBy(() -> JwtSupport.authenticatedUser(missingUserId))
                .isInstanceOf(InvalidBearerTokenException.class);
    }

    @Test
    void authenticationConverterPropagatesInvalidBearerTokenOnBrokenClaims() {
        Jwt broken = jwt(Map.of("sub", "alice", "userId", 1L, "role", "UNKNOWN"));

        assertThatThrownBy(() -> JwtSupport.authenticationConverter().convert(broken).block())
                .isInstanceOf(InvalidBearerTokenException.class);
    }

    private static Jwt jwt(Map<String, Object> claims) {
        return new Jwt(
                "token",
                Instant.now(),
                Instant.now().plusSeconds(60),
                Map.of("alg", "RS256"),
                claims
        );
    }
}
