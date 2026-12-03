package ifmo.poster.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import ifmo.poster.contracts.enums.Role;
import ifmo.poster.contracts.user.UserDto;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.ReactiveAuthorizationManager;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.server.authorization.AuthorizationContext;
import reactor.core.publisher.Mono;

public final class JwtSupport {

    public static final String DEFAULT_ISSUER = "poster-user-service";
    public static final String TOKEN_TYPE_CLAIM = "type";
    public static final String TOKEN_TYPE_ACCESS = "access";
    public static final String TOKEN_TYPE_REFRESH = "refresh";
    public static final String TOKEN_VERSION_CLAIM = "ver";
    public static final String INTERNAL_TOKEN_HEADER = "X-Internal-Token";

    private JwtSupport() {
        throw new AssertionError("Suppress default constructor for noninstantiability");
    }

    public static RSAKey generateRsaKey(String keyId) {
        try {
            KeyPairGenerator keyPairGenerator = KeyPairGenerator.getInstance("RSA");
            keyPairGenerator.initialize(2048);
            KeyPair keyPair = keyPairGenerator.generateKeyPair();
            RSAPublicKey publicKey = (RSAPublicKey) keyPair.getPublic();
            RSAPrivateKey privateKey = (RSAPrivateKey) keyPair.getPrivate();
            String resolvedKeyId = (keyId == null || keyId.isBlank()) ? UUID.randomUUID().toString() : keyId;
            return new RSAKey.Builder(publicKey)
                    .privateKey(privateKey)
                    .keyUse(KeyUse.SIGNATURE)
                    .algorithm(JWSAlgorithm.RS256)
                    .keyID(resolvedKeyId)
                    .build();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("Алгоритм RSA недоступен", ex);
        }
    }

    public static RSAKey loadOrGenerateRsaKey(String publicKeyPem, String privateKeyPem, String keyId) {
        boolean hasPublic = publicKeyPem != null && !publicKeyPem.isBlank();
        boolean hasPrivate = privateKeyPem != null && !privateKeyPem.isBlank();
        if (hasPublic && hasPrivate) {
            String resolvedKeyId = (keyId == null || keyId.isBlank()) ? "poster-rsa-key" : keyId;
            return new RSAKey.Builder(parsePublicKey(publicKeyPem))
                    .privateKey(parsePrivateKey(privateKeyPem))
                    .keyUse(KeyUse.SIGNATURE)
                    .algorithm(JWSAlgorithm.RS256)
                    .keyID(resolvedKeyId)
                    .build();
        }
        if (hasPublic || hasPrivate) {
            throw new IllegalArgumentException(
                    "Необходимо задать оба RSA-ключа (public-key и private-key) или оставить оба пустыми"
            );
        }
        return generateRsaKey(keyId);
    }

    public static RSAPublicKey parsePublicKey(String pemOrBase64) {
        try {
            byte[] decoded = decodeKeyBytes(pemOrBase64, "PUBLIC KEY");
            return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(decoded));
        } catch (NoSuchAlgorithmException | InvalidKeySpecException | IllegalArgumentException ex) {
            throw new IllegalArgumentException("Некорректный RSA public key", ex);
        }
    }

    public static RSAPrivateKey parsePrivateKey(String pemOrBase64) {
        try {
            byte[] decoded = decodeKeyBytes(pemOrBase64, "PRIVATE KEY");
            return (RSAPrivateKey) KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(decoded));
        } catch (NoSuchAlgorithmException | InvalidKeySpecException | IllegalArgumentException ex) {
            throw new IllegalArgumentException("Некорректный RSA private key", ex);
        }
    }

    public static String encodePublicKeyPem(RSAKey rsaKey) {
        try {
            return encodePublicKeyPem(rsaKey.toRSAPublicKey());
        } catch (JOSEException ex) {
            throw new IllegalStateException("Не удалось извлечь RSA public key", ex);
        }
    }

    public static String encodePublicKeyPem(RSAPublicKey publicKey) {
        String encoded = Base64.getEncoder().encodeToString(publicKey.getEncoded());
        return "-----BEGIN PUBLIC KEY-----\n" + encoded + "\n-----END PUBLIC KEY-----";
    }

    public static ReactiveJwtDecoder decoder(RSAPublicKey publicKey) {
        return NimbusReactiveJwtDecoder.withPublicKey(publicKey)
                .signatureAlgorithm(SignatureAlgorithm.RS256)
                .build();
    }

    public static ReactiveJwtDecoder decoderFromJwkSetUri(String jwkSetUri) {
        if (jwkSetUri == null || jwkSetUri.isBlank()) {
            throw new IllegalArgumentException("security.jwt.jwk-set-uri не должен быть пустым");
        }
        return NimbusReactiveJwtDecoder.withJwkSetUri(jwkSetUri)
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                .build();
    }

    public static ReactiveJwtDecoder resourceServerDecoder(String jwkSetUri, String publicKeyPem) {
        if (jwkSetUri != null && !jwkSetUri.isBlank()) {
            return decoderFromJwkSetUri(jwkSetUri);
        }
        if (publicKeyPem != null && !publicKeyPem.isBlank()) {
            return decoder(parsePublicKey(publicKeyPem));
        }
        throw new IllegalStateException("Не задан ни security.jwt.jwk-set-uri, ни security.jwt.public-key");
    }

    public static ReactiveAuthorizationManager<AuthorizationContext> internalServiceAccess(String expectedToken) {
        if (expectedToken == null || expectedToken.isBlank()) {
            throw new IllegalStateException("security.internal.token не должен быть пустым");
        }
        byte[] expected = expectedToken.getBytes(StandardCharsets.UTF_8);
        return (authentication, context) -> {
            String actualHeader = context.getExchange().getRequest().getHeaders().getFirst(INTERNAL_TOKEN_HEADER);
            boolean allowed = actualHeader != null
                    && MessageDigest.isEqual(expected, actualHeader.getBytes(StandardCharsets.UTF_8));
            return Mono.just(new AuthorizationDecision(allowed));
        };
    }

    public static Converter<Jwt, Mono<AbstractAuthenticationToken>> authenticationConverter() {
        return authenticationConverter(user -> Mono.empty());
    }

    public static Converter<Jwt, Mono<AbstractAuthenticationToken>> authenticationConverter(
            Function<AuthenticatedUser, Mono<Void>> activeUserValidator
    ) {
        return jwt -> {
            AuthenticatedUser user;
            try {
                user = authenticatedUser(jwt);
            } catch (InvalidBearerTokenException ex) {
                return Mono.error(ex);
            }
            return activeUserValidator.apply(user)
                    .then(Mono.fromSupplier(() -> {
                        var authorities = List.of(new SimpleGrantedAuthority("ROLE_" + user.role().name()));
                        return new JwtAuthenticationToken(jwt, authorities, user.userName());
                    }));
        };
    }

    /**
     * Сверка JWT с актуальным состоянием учётки (аналог проверок {@code UserDetails}
     * на login: enabled / non-locked + роль и версия токена для отзыва).
     */
    public static void validateActiveUser(AuthenticatedUser actor, UserDto current) {
        if (current == null) {
            throw new InvalidBearerTokenException("Учётная запись не найдена или удалена");
        }
        if (!current.enabled()) {
            throw new InvalidBearerTokenException("Учётная запись отключена");
        }
        if (current.locked()) {
            throw new InvalidBearerTokenException("Учётная запись заблокирована");
        }
        if (current.role() != actor.role()) {
            throw new InvalidBearerTokenException("Роль пользователя изменилась, выполните вход повторно");
        }
        if (current.tokenVersion() != actor.tokenVersion()) {
            throw new InvalidBearerTokenException("Токен отозван, выполните вход повторно");
        }
    }

    public static AuthenticatedUser authenticatedUser(Jwt jwt) {
        if (jwt == null) {
            throw new InvalidBearerTokenException("Отсутствует JWT-токен");
        }
        String tokenType = jwt.getClaimAsString(TOKEN_TYPE_CLAIM);
        if (!TOKEN_TYPE_ACCESS.equals(tokenType)) {
            throw new InvalidBearerTokenException("Требуется access-токен");
        }
        return extractUser(jwt);
    }

    public static AuthenticatedUser authenticatedRefreshUser(Jwt jwt) {
        if (jwt == null) {
            throw new InvalidBearerTokenException("Отсутствует JWT-токен");
        }
        String tokenType = jwt.getClaimAsString(TOKEN_TYPE_CLAIM);
        if (!TOKEN_TYPE_REFRESH.equals(tokenType)) {
            throw new InvalidBearerTokenException("Требуется refresh-токен");
        }
        return extractUser(jwt);
    }

    private static AuthenticatedUser extractUser(Jwt jwt) {
        String subject = jwt.getSubject();
        if (subject == null || subject.isBlank()) {
            throw new InvalidBearerTokenException("В JWT отсутствует subject");
        }
        Number rawId = jwt.getClaim("userId");
        if (rawId == null || rawId.longValue() <= 0) {
            throw new InvalidBearerTokenException("В JWT отсутствует корректный userId");
        }
        String rawRole = jwt.getClaimAsString("role");
        if (rawRole == null || rawRole.isBlank()) {
            throw new InvalidBearerTokenException("В JWT отсутствует role");
        }
        Role role;
        try {
            role = Role.valueOf(rawRole);
        } catch (IllegalArgumentException ex) {
            throw new InvalidBearerTokenException("Неизвестная роль в JWT: " + rawRole, ex);
        }
        Number rawVersion = jwt.getClaim(TOKEN_VERSION_CLAIM);
        long tokenVersion = rawVersion == null ? 0L : rawVersion.longValue();
        if (tokenVersion < 0) {
            throw new InvalidBearerTokenException("Некорректная версия JWT");
        }
        return new AuthenticatedUser(rawId.longValue(), subject, role, tokenVersion);
    }

    public static String encode(
            RSAKey rsaKey,
            AuthenticatedUser user,
            Duration lifetime
    ) {
        return encodeToken(rsaKey, user, lifetime, TOKEN_TYPE_ACCESS);
    }

    public static String encodeRefresh(
            RSAKey rsaKey,
            AuthenticatedUser user,
            Duration lifetime
    ) {
        return encodeToken(rsaKey, user, lifetime, TOKEN_TYPE_REFRESH);
    }

    private static String encodeToken(
            RSAKey rsaKey,
            AuthenticatedUser user,
            Duration lifetime,
            String tokenType
    ) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(DEFAULT_ISSUER)
                .issuedAt(now)
                .expiresAt(now.plus(lifetime))
                .id(UUID.randomUUID().toString())
                .subject(user.userName())
                .claim("userId", user.id())
                .claim("role", user.role().name())
                .claim(TOKEN_TYPE_CLAIM, tokenType)
                .claim(TOKEN_VERSION_CLAIM, user.tokenVersion())
                .build();
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256)
                .keyId(rsaKey.getKeyID())
                .build();
        JwtEncoder encoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(rsaKey)));
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    private static byte[] decodeKeyBytes(String pemOrBase64, String label) {
        String normalized = pemOrBase64
                .replace("-----BEGIN " + label + "-----", "")
                .replace("-----END " + label + "-----", "")
                .replaceAll("\\s+", "");
        return Base64.getDecoder().decode(normalized);
    }
}
