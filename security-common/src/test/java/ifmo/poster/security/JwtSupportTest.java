package ifmo.poster.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.jwk.RSAKey;
import ifmo.poster.contracts.enums.EventStatus;
import ifmo.poster.contracts.enums.Role;
import ifmo.poster.contracts.user.UserDto;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class JwtSupportTest {

    @Test
    void encodesAndDecodesRsaJwtWithClaims() throws Exception {
        RSAKey rsaKey = JwtSupport.generateRsaKey("test-kid");
        AuthenticatedUser actor = new AuthenticatedUser(7L, "alice", Role.ADMIN);

        String token = JwtSupport.encode(rsaKey, actor, Duration.ofMinutes(10));
        Jwt decoded = JwtSupport.decoder(rsaKey.toRSAPublicKey()).decode(token).block();

        assertThat(decoded).isNotNull();
        assertThat(decoded.getHeaders().get("kid")).isEqualTo("test-kid");
        assertThat(decoded.getClaimAsString(JwtSupport.TOKEN_TYPE_CLAIM))
                .isEqualTo(JwtSupport.TOKEN_TYPE_ACCESS);
        AuthenticatedUser parsed = JwtSupport.authenticatedUser(decoded);
        assertThat(parsed).isEqualTo(actor);
        assertThat(parsed.canViewAllEvents()).isTrue();
    }

    @Test
    void rejectsRefreshOrUntypedJwtInAccessConverter() throws Exception {
        RSAKey rsaKey = JwtSupport.generateRsaKey("test-kid");
        AuthenticatedUser actor = new AuthenticatedUser(7L, "alice", Role.USER);

        String refreshToken = JwtSupport.encodeRefresh(rsaKey, actor, Duration.ofHours(1));
        Jwt decodedRefresh = JwtSupport.decoder(rsaKey.toRSAPublicKey()).decode(refreshToken).block();
        assertThat(decodedRefresh).isNotNull();

        assertThatThrownBy(() -> JwtSupport.authenticatedUser(decodedRefresh))
                .isInstanceOf(InvalidBearerTokenException.class);
        assertThatThrownBy(() -> JwtSupport.authenticationConverter().convert(decodedRefresh).block())
                .isInstanceOf(InvalidBearerTokenException.class);
        assertThat(JwtSupport.authenticatedRefreshUser(decodedRefresh)).isEqualTo(actor);

        Jwt untyped = jwt(Map.of("sub", "alice", "userId", 1L, "role", "USER"));
        assertThatThrownBy(() -> JwtSupport.authenticatedUser(untyped))
                .isInstanceOf(InvalidBearerTokenException.class);
    }

    @Test
    void rejectsJwtWithMissingOrUnknownRoleAsInvalidBearerToken() {
        Jwt missingRole = jwt(Map.of("sub", "alice", "userId", 1L, "type", "access"));
        assertThatThrownBy(() -> JwtSupport.authenticatedUser(missingRole))
                .isInstanceOf(InvalidBearerTokenException.class);

        Jwt invalidRole = jwt(Map.of("sub", "alice", "userId", 1L, "role", "HACKER", "type", "access"));
        assertThatThrownBy(() -> JwtSupport.authenticatedUser(invalidRole))
                .isInstanceOf(InvalidBearerTokenException.class);

        Jwt missingUserId = jwt(Map.of("sub", "alice", "role", "USER", "type", "access"));
        assertThatThrownBy(() -> JwtSupport.authenticatedUser(missingUserId))
                .isInstanceOf(InvalidBearerTokenException.class);
    }

    @Test
    void authenticationConverterPropagatesInvalidBearerTokenOnBrokenClaims() {
        Jwt broken = jwt(Map.of("sub", "alice", "userId", 1L, "role", "UNKNOWN", "type", "access"));

        assertThatThrownBy(() -> JwtSupport.authenticationConverter().convert(broken).block())
                .isInstanceOf(InvalidBearerTokenException.class);
    }

    @Test
    void validateActiveUserRejectsDeletedDisabledLockedRoleMismatchAndVersionMismatch() {
        AuthenticatedUser actor = new AuthenticatedUser(10L, "alice", Role.USER, 2L);

        JwtSupport.validateActiveUser(actor, new UserDto(10L, "alice", "a@b.c", Role.USER, true, false, 2L));

        assertThatThrownBy(() -> JwtSupport.validateActiveUser(actor, null))
                .isInstanceOf(InvalidBearerTokenException.class);
        assertThatThrownBy(() -> JwtSupport.validateActiveUser(
                actor, new UserDto(10L, "alice", "a@b.c", Role.USER, false, false, 2L)))
                .isInstanceOf(InvalidBearerTokenException.class);
        assertThatThrownBy(() -> JwtSupport.validateActiveUser(
                actor, new UserDto(10L, "alice", "a@b.c", Role.USER, true, true, 2L)))
                .isInstanceOf(InvalidBearerTokenException.class);
        assertThatThrownBy(() -> JwtSupport.validateActiveUser(
                actor, new UserDto(10L, "alice", "a@b.c", Role.ADMIN, true, false, 2L)))
                .isInstanceOf(InvalidBearerTokenException.class);
        assertThatThrownBy(() -> JwtSupport.validateActiveUser(
                actor, new UserDto(10L, "alice", "a@b.c", Role.USER, true, false, 3L)))
                .isInstanceOf(InvalidBearerTokenException.class);
    }

    @Test
    void accessGuardEvaluatesOwnershipRolesAndEventVisibility() {
        AccessGuard guard = new AccessGuard();
        var userAuth = auth(10L, "user", Role.USER);
        var adminAuth = auth(20L, "admin", Role.ADMIN);
        var censorAuth = auth(30L, "censor", Role.CENSOR);
        var supervisorAuth = auth(1L, "boss", Role.SUPERVISOR);

        assertThat(guard.owns(10L, userAuth)).isTrue();
        assertThat(guard.owns(99L, userAuth)).isFalse();
        assertThat(guard.isSupervisorOrOwns(99L, supervisorAuth)).isTrue();
        assertThat(guard.isSupervisorOrOwns(99L, userAuth)).isFalse();

        assertThat(guard.canManageCatalog(adminAuth)).isTrue();
        assertThat(guard.canManageCatalog(censorAuth)).isFalse();
        assertThat(guard.canModerate(censorAuth)).isTrue();
        assertThat(guard.canModerate(adminAuth)).isFalse();

        assertThat(guard.canViewEvent(EventStatus.ACTIVE, userAuth)).isTrue();
        assertThat(guard.canViewEvent(EventStatus.BLOCKED, userAuth)).isFalse();
        assertThat(guard.canViewEvent(EventStatus.PENDING, censorAuth)).isTrue();
        assertThat(guard.canFilterEventStatus(EventStatus.BLOCKED, userAuth)).isFalse();
        assertThat(guard.canFilterEventStatus(EventStatus.ACTIVE, userAuth)).isTrue();

        assertThat(guard.canParticipateInEvents(userAuth)).isTrue();
        assertThat(guard.canParticipateInEvents(supervisorAuth)).isTrue();
        assertThat(guard.canParticipateInEvents(adminAuth)).isFalse();
        assertThat(guard.canParticipateInEvents(censorAuth)).isFalse();

        assertThat(guard.canManageParticipantRecord(10L, userAuth)).isTrue();
        assertThat(guard.canManageParticipantRecord(99L, userAuth)).isFalse();
        assertThat(guard.canManageParticipantRecord(99L, supervisorAuth)).isTrue();
        assertThat(guard.canManageParticipantRecord(20L, adminAuth)).isFalse();
        assertThat(guard.canManageParticipantRecord(30L, censorAuth)).isFalse();

        assertThat(guard.canFilterParticipantRecords(null, userAuth)).isTrue();
        assertThat(guard.canFilterParticipantRecords(10L, userAuth)).isTrue();
        assertThat(guard.canFilterParticipantRecords(99L, userAuth)).isFalse();
        assertThat(guard.canFilterParticipantRecords(99L, supervisorAuth)).isTrue();
        assertThat(guard.canFilterParticipantRecords(null, adminAuth)).isFalse();
        assertThat(guard.canFilterParticipantRecords(null, censorAuth)).isFalse();
    }

    private static JwtAuthenticationToken auth(Long userId, String userName, Role role) {
        Jwt token = jwt(Map.of("sub", userName, "userId", userId, "role", role.name(), "type", "access"));
        return new JwtAuthenticationToken(token, List.of(new SimpleGrantedAuthority("ROLE_" + role.name())), userName);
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
