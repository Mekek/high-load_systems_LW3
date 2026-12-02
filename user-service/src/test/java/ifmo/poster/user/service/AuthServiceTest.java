package ifmo.poster.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.nimbusds.jose.jwk.RSAKey;
import ifmo.poster.contracts.enums.Role;
import ifmo.poster.security.AuthenticatedUser;
import ifmo.poster.security.JwtSupport;
import ifmo.poster.user.dto.LoginRequest;
import ifmo.poster.user.dto.RefreshTokenRequest;
import ifmo.poster.user.dto.TokenResponse;
import ifmo.poster.user.entity.User;
import ifmo.poster.user.exception.AuthenticationFailedException;
import ifmo.poster.user.security.PosterUserDetails;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock
    UserDetailsService userDetailsService;

    @Mock
    JwtTokenService jwtTokenService;

    RSAKey rsaKey;
    PasswordEncoder passwordEncoder;
    AuthService authService;

    @BeforeEach
    void setUp() throws Exception {
        rsaKey = JwtSupport.generateRsaKey("auth-test-key");
        ReactiveJwtDecoder jwtDecoder = JwtSupport.decoder(rsaKey.toRSAPublicKey());
        passwordEncoder = new BCryptPasswordEncoder();
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(userDetailsService);
        provider.setPasswordEncoder(passwordEncoder);
        AuthenticationManager authenticationManager = new ProviderManager(provider);
        authService = new AuthService(authenticationManager, jwtTokenService, jwtDecoder, userDetailsService);
    }

    @Test
    void acceptsCorrectPasswordAndReturnsToken() {
        User user = user("alice", "Correct123!");
        TokenResponse expected = new TokenResponse("jwt", "refresh", "Bearer", 3600);
        when(userDetailsService.loadUserByUsername("alice")).thenReturn(new PosterUserDetails(user));
        when(jwtTokenService.issue(user)).thenReturn(expected);

        TokenResponse actual = authService.login(new LoginRequest("alice", "Correct123!")).block();

        assertThat(actual).isEqualTo(expected);
    }

    @Test
    void rejectsWrongPasswordWithoutExplainingWhichFieldIsWrong() {
        when(userDetailsService.loadUserByUsername("alice"))
                .thenReturn(new PosterUserDetails(user("alice", "Correct123!")));

        assertThatThrownBy(() -> authService.login(new LoginRequest("alice", "wrong")).block())
                .isInstanceOf(AuthenticationFailedException.class)
                .hasMessage("Неверное имя пользователя или пароль");
    }

    @Test
    void rejectsUnknownUserWithSamePublicMessage() {
        when(userDetailsService.loadUserByUsername("missing"))
                .thenThrow(new UsernameNotFoundException("missing"));

        assertThatThrownBy(() -> authService.login(new LoginRequest("missing", "wrong")).block())
                .isInstanceOf(AuthenticationFailedException.class)
                .hasMessage("Неверное имя пользователя или пароль");
    }

    @Test
    void refreshesPairWithValidRefreshToken() {
        User user = user("alice", "Correct123!");
        String refreshJwt = JwtSupport.encodeRefresh(
                rsaKey,
                new AuthenticatedUser(1L, "alice", Role.USER),
                Duration.ofDays(1)
        );
        TokenResponse expected = new TokenResponse("new-access", "new-refresh", "Bearer", 3600);
        when(userDetailsService.loadUserByUsername("alice")).thenReturn(new PosterUserDetails(user));
        when(jwtTokenService.issue(user)).thenReturn(expected);

        TokenResponse actual = authService.refresh(new RefreshTokenRequest(refreshJwt)).block();

        assertThat(actual).isEqualTo(expected);
    }

    @Test
    void rejectsAccessTokenOrDeletedUserOnRefresh() {
        String accessJwt = JwtSupport.encode(
                rsaKey,
                new AuthenticatedUser(1L, "alice", Role.USER),
                Duration.ofMinutes(10)
        );
        assertThatThrownBy(() -> authService.refresh(new RefreshTokenRequest(accessJwt)).block())
                .isInstanceOf(AuthenticationFailedException.class);

        String refreshJwt = JwtSupport.encodeRefresh(
                rsaKey,
                new AuthenticatedUser(1L, "deleted_user", Role.USER),
                Duration.ofDays(1)
        );
        when(userDetailsService.loadUserByUsername("deleted_user"))
                .thenThrow(new UsernameNotFoundException("deleted_user"));

        assertThatThrownBy(() -> authService.refresh(new RefreshTokenRequest(refreshJwt)).block())
                .isInstanceOf(AuthenticationFailedException.class);
    }

    @Test
    void rejectsDisabledAndLockedUsersOnLoginAndRefresh() {
        User disabled = user("disabled_user", "Correct123!");
        disabled.setEnabled(false);
        when(userDetailsService.loadUserByUsername("disabled_user")).thenReturn(new PosterUserDetails(disabled));

        assertThatThrownBy(() -> authService.login(new LoginRequest("disabled_user", "Correct123!")).block())
                .isInstanceOf(AuthenticationFailedException.class)
                .hasMessage("Учётная запись отключена");

        String disabledRefresh = JwtSupport.encodeRefresh(
                rsaKey,
                new AuthenticatedUser(1L, "disabled_user", Role.USER),
                Duration.ofDays(1)
        );
        assertThatThrownBy(() -> authService.refresh(new RefreshTokenRequest(disabledRefresh)).block())
                .isInstanceOf(AuthenticationFailedException.class)
                .hasMessage("Учётная запись отключена");

        User locked = user("locked_user", "Correct123!");
        locked.setLocked(true);
        when(userDetailsService.loadUserByUsername("locked_user")).thenReturn(new PosterUserDetails(locked));

        assertThatThrownBy(() -> authService.login(new LoginRequest("locked_user", "Correct123!")).block())
                .isInstanceOf(AuthenticationFailedException.class)
                .hasMessage("Учётная запись заблокирована");

        String lockedRefresh = JwtSupport.encodeRefresh(
                rsaKey,
                new AuthenticatedUser(1L, "locked_user", Role.USER),
                Duration.ofDays(1)
        );
        assertThatThrownBy(() -> authService.refresh(new RefreshTokenRequest(lockedRefresh)).block())
                .isInstanceOf(AuthenticationFailedException.class)
                .hasMessage("Учётная запись заблокирована");
    }

    @Test
    void rejectsRevokedRefreshTokenWhenTokenVersionChanged() {
        User user = user("alice", "Correct123!");
        user.incrementTokenVersion();
        String staleRefreshJwt = JwtSupport.encodeRefresh(
                rsaKey,
                new AuthenticatedUser(1L, "alice", Role.USER, 0L),
                Duration.ofDays(1)
        );
        when(userDetailsService.loadUserByUsername("alice")).thenReturn(new PosterUserDetails(user));

        assertThatThrownBy(() -> authService.refresh(new RefreshTokenRequest(staleRefreshJwt)).block())
                .isInstanceOf(AuthenticationFailedException.class)
                .hasMessage("Токен отозван, выполните вход повторно");
    }

    private User user(String userName, String rawPassword) {
        User user = new User();
        user.setId(1L);
        user.setUserName(userName);
        user.setRole(Role.USER);
        user.setPasswordHash(passwordEncoder.encode(rawPassword));
        return user;
    }
}
