package ifmo.poster.user.service;

import ifmo.poster.security.AuthenticatedUser;
import ifmo.poster.security.JwtSupport;
import ifmo.poster.user.dto.LoginRequest;
import ifmo.poster.user.dto.RefreshTokenRequest;
import ifmo.poster.user.dto.TokenResponse;
import ifmo.poster.user.entity.User;
import ifmo.poster.user.exception.AuthenticationFailedException;
import ifmo.poster.user.security.PosterUserDetails;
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
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Service
public class AuthService {

    private final AuthenticationManager authenticationManager;
    private final JwtTokenService jwtTokenService;
    private final ReactiveJwtDecoder jwtDecoder;
    private final UserDetailsService userDetailsService;

    public AuthService(
            AuthenticationManager authenticationManager,
            JwtTokenService jwtTokenService,
            ReactiveJwtDecoder jwtDecoder,
            UserDetailsService userDetailsService
    ) {
        this.authenticationManager = authenticationManager;
        this.jwtTokenService = jwtTokenService;
        this.jwtDecoder = jwtDecoder;
        this.userDetailsService = userDetailsService;
    }

    public Mono<TokenResponse> login(LoginRequest request) {
        return Mono.fromCallable(() -> authenticate(request))
                .subscribeOn(Schedulers.boundedElastic());
    }

    public Mono<TokenResponse> refresh(RefreshTokenRequest request) {
        return jwtDecoder.decode(request.refreshToken())
                .onErrorMap(
                        JwtException.class,
                        ex -> new AuthenticationFailedException("Недействительный или просроченный refresh-токен")
                )
                .flatMap(jwt -> {
                    AuthenticatedUser refreshUser;
                    try {
                        refreshUser = JwtSupport.authenticatedRefreshUser(jwt);
                    } catch (InvalidBearerTokenException ex) {
                        return Mono.error(new AuthenticationFailedException(
                                "Недействительный или просроченный refresh-токен"
                        ));
                    }
                    return Mono.fromCallable(() -> issueRefreshedTokens(refreshUser))
                            .subscribeOn(Schedulers.boundedElastic());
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

    private TokenResponse issueRefreshedTokens(AuthenticatedUser refreshUser) {
        PosterUserDetails userDetails;
        try {
            userDetails = (PosterUserDetails) userDetailsService.loadUserByUsername(refreshUser.userName());
        } catch (UsernameNotFoundException ex) {
            throw new AuthenticationFailedException("Недействительный или просроченный refresh-токен");
        }
        User domainUser = userDetails.getDomainUser();
        if (!refreshUser.owns(domainUser.getId())) {
            throw new AuthenticationFailedException("Недействительный или просроченный refresh-токен");
        }
        if (domainUser.getTokenVersion() != refreshUser.tokenVersion()) {
            throw new AuthenticationFailedException("Токен отозван, выполните вход повторно");
        }
        if (!domainUser.isEnabled()) {
            throw new AuthenticationFailedException("Учётная запись отключена");
        }
        if (domainUser.isLocked()) {
            throw new AuthenticationFailedException("Учётная запись заблокирована");
        }
        return jwtTokenService.issue(domainUser);
    }
}
