package ifmo.poster.user.service;

import com.nimbusds.jose.jwk.RSAKey;
import ifmo.poster.security.JwtSupport;
import ifmo.poster.user.dto.TokenResponse;
import ifmo.poster.user.entity.User;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

@Service
public class JwtTokenService {

    private final JwtEncoder jwtEncoder;
    private final RSAKey rsaKey;
    private final long expirationSeconds;
    private final long refreshExpirationSeconds;

    public JwtTokenService(
            JwtEncoder jwtEncoder,
            RSAKey rsaKey,
            @Value("${security.jwt.expiration-seconds:3600}") long expirationSeconds,
            @Value("${security.jwt.refresh-expiration-seconds:604800}") long refreshExpirationSeconds
    ) {
        this.jwtEncoder = jwtEncoder;
        this.rsaKey = rsaKey;
        this.expirationSeconds = expirationSeconds;
        this.refreshExpirationSeconds = refreshExpirationSeconds;
    }

    public TokenResponse issue(User user) {
        Instant now = Instant.now();
        String accessToken = encodeToken(user, now, expirationSeconds, JwtSupport.TOKEN_TYPE_ACCESS);
        String refreshToken = encodeToken(user, now, refreshExpirationSeconds, JwtSupport.TOKEN_TYPE_REFRESH);
        return new TokenResponse(accessToken, refreshToken, "Bearer", expirationSeconds);
    }

    private String encodeToken(User user, Instant now, long ttlSeconds, String tokenType) {
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(JwtSupport.DEFAULT_ISSUER)
                .issuedAt(now)
                .expiresAt(now.plusSeconds(ttlSeconds))
                .id(UUID.randomUUID().toString())
                .subject(user.getUserName())
                .claim("userId", user.getId())
                .claim("role", user.getRole().name())
                .claim(JwtSupport.TOKEN_TYPE_CLAIM, tokenType)
                .claim(JwtSupport.TOKEN_VERSION_CLAIM, user.getTokenVersion())
                .build();
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256)
                .keyId(rsaKey.getKeyID())
                .build();
        return jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }
}
