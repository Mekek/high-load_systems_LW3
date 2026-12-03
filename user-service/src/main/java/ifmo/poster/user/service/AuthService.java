package ifmo.poster.user.service;

import ifmo.poster.security.AuthenticatedUser;
import ifmo.poster.security.JwtSupport;
import ifmo.poster.user.dto.LoginRequest;
import ifmo.poster.user.dto.RefreshTokenRequest;
import ifmo.poster.user.dto.TokenResponse;
import ifmo.poster.user.entity.RevokedRefreshToken;
import ifmo.poster.user.entity.User;
import ifmo.poster.user.exception.AuthenticationFailedException;
import ifmo.poster.user.repository.RevokedRefreshTokenRepository;
import ifmo.poster.user.security.PosterUserDetails;
import java.time.Instant;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Service
public class AuthService {

    private static final String INVALID_REFRESH_MESSAGE = "Недействительный или просроченный refresh-токен";
    private static final String REVOKED_REFRESH_MESSAGE = "Refresh-токен уже использован или отозван";

    private final AuthenticationManager authenticationManager;
    private final JwtTokenService jwtTokenService;
    private final ReactiveJwtDecoder jwtDecoder;
    private final UserDetailsService userDetailsService;
    private final RevokedRefreshTokenRepository revokedRefreshTokenRepository;
    private final TransactionTemplate transactionTemplate;

    public AuthService(
            AuthenticationManager authenticationManager,
            JwtTokenService jwtTokenService,
            ReactiveJwtDecoder jwtDecoder,
            UserDetailsService userDetailsService,
            RevokedRefreshTokenRepository revokedRefreshTokenRepository,
            TransactionTemplate transactionTemplate
    ) {
        this.authenticationManager = authenticationManager;
        this.jwtTokenService = jwtTokenService;
        this.jwtDecoder = jwtDecoder;
        this.userDetailsService = userDetailsService;
        this.revokedRefreshTokenRepository = revokedRefreshTokenRepository;
        this.transactionTemplate = transactionTemplate;
    }

    public Mono<TokenResponse> login(LoginRequest request) {
        return Mono.fromCallable(() -> authenticate(request))
                .subscribeOn(Schedulers.boundedElastic());
    }

    public Mono<TokenResponse> refresh(RefreshTokenRequest request) {
        return decodeRefreshJwt(request.refreshToken())
                .flatMap(token -> Mono.fromCallable(() -> issueRefreshedTokens(token))
                        .subscribeOn(Schedulers.boundedElastic()));
    }

    public Mono<Void> logout(RefreshTokenRequest request) {
        return decodeRefreshJwt(request.refreshToken())
                .flatMap(token -> Mono.<Void>fromRunnable(() -> revokeRefreshToken(token))
                        .subscribeOn(Schedulers.boundedElastic()));
    }

    @Scheduled(fixedDelayString = "${security.jwt.revoked-cleanup-interval-ms:3600000}")
    public int purgeExpiredRefreshTokens() {
        return revokedRefreshTokenRepository.deleteAllExpiredBefore(Instant.now());
    }

    private Mono<DecodedRefreshToken> decodeRefreshJwt(String refreshToken) {
        return jwtDecoder.decode(refreshToken)
                .onErrorMap(
                        JwtException.class,
                        ex -> new AuthenticationFailedException(INVALID_REFRESH_MESSAGE)
                )
                .flatMap(jwt -> {
                    AuthenticatedUser refreshUser;
                    try {
                        refreshUser = JwtSupport.authenticatedRefreshUser(jwt);
                    } catch (InvalidBearerTokenException ex) {
                        return Mono.error(new AuthenticationFailedException(INVALID_REFRESH_MESSAGE));
                    }
                    String jti = jwt.getId();
                    Instant expiresAt = jwt.getExpiresAt();
                    if (jti == null || jti.isBlank() || expiresAt == null) {
                        return Mono.error(new AuthenticationFailedException(INVALID_REFRESH_MESSAGE));
                    }
                    return Mono.just(new DecodedRefreshToken(refreshUser, jti, expiresAt));
                });
    }

    private TokenResponse authenticate(LoginRequest request) {
        Authentication authentication;
        try {
            authentication = authenticationManager.authenticate(
                    UsernamePasswordAuthenticationToken.unauthenticated(request.userName(), request.password())
            );
        } catch (DisabledException ex) {
            throw new AuthenticationFailedException("Учётная запись отключена");
        } catch (LockedException ex) {
            throw new AuthenticationFailedException("Учётная запись заблокирована");
        } catch (AuthenticationException ex) {
            throw new AuthenticationFailedException("Неверное имя пользователя или пароль");
        }
        PosterUserDetails userDetails = (PosterUserDetails) authentication.getPrincipal();
        return jwtTokenService.issue(userDetails.getDomainUser());
    }

    private TokenResponse issueRefreshedTokens(DecodedRefreshToken token) {
        return transactionTemplate.execute(status -> {
            if (revokedRefreshTokenRepository.existsById(token.jti())) {
                throw new AuthenticationFailedException(REVOKED_REFRESH_MESSAGE);
            }
            AuthenticatedUser refreshUser = token.user();
            PosterUserDetails userDetails;
            try {
                userDetails = (PosterUserDetails) userDetailsService.loadUserByUsername(refreshUser.userName());
            } catch (UsernameNotFoundException ex) {
                throw new AuthenticationFailedException(INVALID_REFRESH_MESSAGE);
            }
            User domainUser = userDetails.getDomainUser();
            if (!refreshUser.owns(domainUser.getId())) {
                throw new AuthenticationFailedException(INVALID_REFRESH_MESSAGE);
            }
            if (domainUser.getTokenVersion() != refreshUser.tokenVersion()) {
                throw new AuthenticationFailedException("Токен отозван, выполните вход повторно");
            }
            if (!userDetails.isEnabled()) {
                throw new AuthenticationFailedException("Учётная запись отключена");
            }
            if (!userDetails.isAccountNonLocked()) {
                throw new AuthenticationFailedException("Учётная запись заблокирована");
            }
            try {
                revokedRefreshTokenRepository.saveAndFlush(new RevokedRefreshToken(
                        token.jti(),
                        domainUser.getId(),
                        token.expiresAt(),
                        Instant.now()
                ));
            } catch (DataIntegrityViolationException ex) {
                throw new AuthenticationFailedException(REVOKED_REFRESH_MESSAGE);
            }
            return jwtTokenService.issue(domainUser);
        });
    }

    private void revokeRefreshToken(DecodedRefreshToken token) {
        transactionTemplate.executeWithoutResult(status -> {
            if (revokedRefreshTokenRepository.existsById(token.jti())) {
                return;
            }
            try {
                revokedRefreshTokenRepository.saveAndFlush(new RevokedRefreshToken(
                        token.jti(),
                        token.user().id(),
                        token.expiresAt(),
                        Instant.now()
                ));
            } catch (DataIntegrityViolationException ignored) {
                // Повторный или параллельный logout с тем же токеном идемпотентен
            }
        });
    }

    private record DecodedRefreshToken(AuthenticatedUser user, String jti, Instant expiresAt) {
    }
}
