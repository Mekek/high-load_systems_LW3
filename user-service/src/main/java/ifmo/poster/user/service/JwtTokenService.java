package ifmo.poster.user.service;

import com.nimbusds.jose.jwk.RSAKey;
import ifmo.poster.security.AuthenticatedUser;
import ifmo.poster.security.JwtSupport;
import ifmo.poster.user.dto.TokenResponse;
import ifmo.poster.user.entity.User;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class JwtTokenService {

    private final RSAKey rsaKey;
    private final long expirationSeconds;
    private final long refreshExpirationSeconds;

    public JwtTokenService(
            RSAKey rsaKey,
            @Value("${security.jwt.expiration-seconds:3600}") long expirationSeconds,
            @Value("${security.jwt.refresh-expiration-seconds:604800}") long refreshExpirationSeconds
    ) {
        this.rsaKey = rsaKey;
        this.expirationSeconds = expirationSeconds;
        this.refreshExpirationSeconds = refreshExpirationSeconds;
    }

    public TokenResponse issue(User user) {
        AuthenticatedUser actor = new AuthenticatedUser(
                user.getId(),
                user.getUserName(),
                user.getRole(),
                user.getTokenVersion()
        );
        String accessToken = JwtSupport.encode(rsaKey, actor, Duration.ofSeconds(expirationSeconds));
        String refreshToken = JwtSupport.encodeRefresh(
                rsaKey,
                actor,
                Duration.ofSeconds(refreshExpirationSeconds)
        );
        return new TokenResponse(accessToken, refreshToken, "Bearer", expirationSeconds);
    }
}
