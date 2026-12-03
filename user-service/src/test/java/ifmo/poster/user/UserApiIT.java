package ifmo.poster.user;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.jwk.RSAKey;
import ifmo.poster.contracts.enums.Role;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import java.time.Duration;
import ifmo.poster.security.AuthenticatedUser;
import ifmo.poster.security.JwtSupport;
import ifmo.poster.user.entity.RevokedRefreshToken;
import ifmo.poster.user.entity.User;
import ifmo.poster.user.repository.RevokedRefreshTokenRepository;
import ifmo.poster.user.repository.UserRepository;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.reactive.server.WebTestClient;
import ifmo.poster.contracts.support.PostgresTestImage;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@AutoConfigureWebTestClient(timeout = "30s")
@Testcontainers
class UserApiIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse(PostgresTestImage.resolve())
    );

    @Autowired
    WebTestClient webTestClient;

    @Autowired
    RSAKey jwtRsaKey;

    @Autowired
    UserRepository userRepository;

    @Autowired
    RevokedRefreshTokenRepository revokedRefreshTokenRepository;

    @Autowired
    ReactiveJwtDecoder jwtDecoder;

    @Autowired
    PasswordEncoder passwordEncoder;

    @BeforeEach
    void authorizeAsAdmin() {
        User admin = userRepository.findByUserName("test-admin")
                .orElseGet(() -> {
                    User entity = new User();
                    entity.setUserName("test-admin");
                    entity.setEmail("test-admin@example.com");
                    entity.setPasswordHash(passwordEncoder.encode("AdminPass1!"));
                    entity.setRole(Role.ADMIN);
                    entity.setEnabled(true);
                    entity.setLocked(false);
                    return userRepository.save(entity);
                });
        String token = JwtSupport.encode(
                jwtRsaKey,
                new AuthenticatedUser(
                        admin.getId(),
                        admin.getUserName(),
                        admin.getRole(),
                        admin.getTokenVersion()
                ),
                Duration.ofHours(1)
        );
        webTestClient = webTestClient.mutate()
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
    }

    @Test
    void userCrudAndInternalEndpoint() {
        Long userId = createUser("alice01", "alice@example.com");

        webTestClient.get()
                .uri("/api/users/{id}", userId)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.userName").isEqualTo("alice01");

        webTestClient.get()
                .uri(uriBuilder -> uriBuilder.path("/api/users").queryParam("page", 0).queryParam("size", 20).build())
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$").isArray();

        webTestClient.get()
                .uri("/internal/users/{id}", userId)
                .exchange()
                .expectStatus().isForbidden();

        webTestClient.get()
                .uri("/internal/users/{id}", userId)
                .header(JwtSupport.INTERNAL_TOKEN_HEADER, "test-internal-token")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.userName").isEqualTo("alice01");

        webTestClient.put()
                .uri("/api/users/{id}", userId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "userName", "alice02",
                        "email", "alice2@example.com",
                        "role", Role.ADMIN.name()
                ))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.userName").isEqualTo("alice02")
                .jsonPath("$.role").isEqualTo("ADMIN");

        webTestClient.delete()
                .uri("/api/users/{id}", userId)
                .exchange()
                .expectStatus().isNoContent();

        webTestClient.get()
                .uri("/api/users/{id}", userId)
                .exchange()
                .expectStatus().isNotFound();
    }

    @Test
    void notificationCrudExposesTotalCountHeader() {
        Long userId = createUser("notify_user", "notify@example.com");

        webTestClient.post()
                .uri("/api/notifications")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "userId", userId,
                        "title", "Hello",
                        "message", "World"
                ))
                .exchange()
                .expectStatus().isCreated()
                .expectBody()
                .jsonPath("$.title").isEqualTo("Hello");

        webTestClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/notifications")
                        .queryParam("userId", userId)
                        .queryParam("page", 0)
                        .queryParam("size", 10)
                        .build())
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Total-Count", "1")
                .expectBody()
                .jsonPath("$.length()").isEqualTo(1);
    }

    @Test
    void rejectsInvalidUserPayload() {
        webTestClient.post()
                .uri("/api/users")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "userName", "ab",
                        "email", "not-an-email",
                        "role", Role.USER.name()
                ))
                .exchange()
                .expectStatus().isBadRequest();
    }

    @Test
    void rejectsDuplicateUsername() {
        createUser("unique_name", "first@example.com");

        webTestClient.post()
                .uri("/api/users")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "userName", "unique_name",
                        "email", "second@example.com",
                        "password", "Password1!",
                        "role", Role.USER.name()
                ))
                .exchange()
                .expectStatus().isEqualTo(409);
    }

    @Test
    void bulkCreateUsersAndClearDatabase() {
        webTestClient.post()
                .uri("/api/users/bulk")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "users", List.of(
                                Map.of(
                                        "userName", "bulk_user_01",
                                        "email", "bulk1@example.com",
                                        "password", "Password1!",
                                        "role", Role.USER.name()
                                ),
                                Map.of(
                                        "userName", "bulk_user_02",
                                        "email", "bulk2@example.com",
                                        "password", "Password1!",
                                        "role", Role.ADMIN.name()
                                )
                        )
                ))
                .exchange()
                .expectStatus().isCreated()
                .expectBody()
                .jsonPath("$.length()").isEqualTo(2)
                .jsonPath("$[0].userName").isEqualTo("bulk_user_01")
                .jsonPath("$[1].userName").isEqualTo("bulk_user_02");

        webTestClient.get()
                .uri(uriBuilder -> uriBuilder.path("/api/users").queryParam("page", 0).queryParam("size", 50).build())
                .exchange()
                .expectStatus().isOk()
                .expectHeader().exists("X-Total-Count");

        webTestClient.delete()
                .uri("/api/users/data")
                .exchange()
                .expectStatus().isNoContent();

        assertThat(userRepository.count()).isZero();

        webTestClient.get()
                .uri(uriBuilder -> uriBuilder.path("/api/users").queryParam("page", 0).queryParam("size", 20).build())
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void rejectsEmptyBulkCreateUsers() {
        webTestClient.post()
                .uri("/api/users/bulk")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("users", List.of()))
                .exchange()
                .expectStatus().isBadRequest();
    }

    @Test
    void loginReturnsJwtAndPasswordIsNeverReturned() {
        Long userId = createUser("login_user", "login@example.com");

        @SuppressWarnings("unchecked")
        Map<String, Object> tokens = webTestClient.post()
                .uri("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "userName", "login_user",
                        "password", "Password1!"
                ))
                .exchange()
                .expectStatus().isOk()
                .expectBody(Map.class)
                .returnResult()
                .getResponseBody();

        assertThat(tokens).isNotNull();
        assertThat(tokens.get("accessToken")).asString().isNotBlank();
        assertThat(tokens.get("refreshToken")).asString().isNotBlank();
        assertThat(tokens.get("tokenType")).isEqualTo("Bearer");
        assertThat(tokens).doesNotContainKeys("password", "passwordHash");

        String accessToken = (String) tokens.get("accessToken");
        String refreshToken = (String) tokens.get("refreshToken");

        Jwt decodedAccess = jwtDecoder.decode(accessToken).block();
        Jwt decodedRefresh = jwtDecoder.decode(refreshToken).block();
        assertThat(decodedAccess).isNotNull();
        assertThat(decodedRefresh).isNotNull();
        assertThat(UUID.fromString(decodedAccess.getId())).isNotNull();
        assertThat(UUID.fromString(decodedRefresh.getId())).isNotNull();
        assertThat(decodedAccess.getId()).isNotEqualTo(decodedRefresh.getId());

        // Refresh-токен нельзя использовать как Bearer access-токен
        webTestClient.mutate()
                .defaultHeaders(headers -> headers.setBearerAuth(refreshToken))
                .build()
                .get()
                .uri("/api/users/me")
                .exchange()
                .expectStatus().isUnauthorized();

        // Access-токен нельзя передать в /api/auth/refresh
        webTestClient.mutate()
                .defaultHeaders(headers -> headers.remove(HttpHeaders.AUTHORIZATION))
                .build()
                .post()
                .uri("/api/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("refreshToken", accessToken))
                .exchange()
                .expectStatus().isUnauthorized();

        // Корректный refreshToken возвращает новую пару
        @SuppressWarnings("unchecked")
        Map<String, Object> refreshed = webTestClient.mutate()
                .defaultHeaders(headers -> headers.remove(HttpHeaders.AUTHORIZATION))
                .build()
                .post()
                .uri("/api/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("refreshToken", refreshToken))
                .exchange()
                .expectStatus().isOk()
                .expectBody(Map.class)
                .returnResult()
                .getResponseBody();

        assertThat(refreshed).isNotNull();
        String newAccessToken = (String) refreshed.get("accessToken");
        String newRefreshToken = (String) refreshed.get("refreshToken");
        assertThat(newAccessToken).isNotBlank().isNotEqualTo(accessToken);
        assertThat(newRefreshToken).isNotBlank();

        // Повторное использование погашенного refreshToken отклоняется
        webTestClient.mutate()
                .defaultHeaders(headers -> headers.remove(HttpHeaders.AUTHORIZATION))
                .build()
                .post()
                .uri("/api/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("refreshToken", refreshToken))
                .exchange()
                .expectStatus().isUnauthorized();

        // Смена роли поднимает tokenVersion — старые access/refresh отзываются
        webTestClient.put()
                .uri("/api/users/{id}", userId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "userName", "login_user",
                        "email", "login@example.com",
                        "role", Role.ADMIN.name()
                ))
                .exchange()
                .expectStatus().isOk();

        webTestClient.mutate()
                .defaultHeaders(headers -> headers.setBearerAuth(newAccessToken))
                .build()
                .get()
                .uri("/api/users/me")
                .exchange()
                .expectStatus().isUnauthorized();

        webTestClient.mutate()
                .defaultHeaders(headers -> headers.remove(HttpHeaders.AUTHORIZATION))
                .build()
                .post()
                .uri("/api/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("refreshToken", newRefreshToken))
                .exchange()
                .expectStatus().isUnauthorized();

        @SuppressWarnings("unchecked")
        Map<String, Object> reLogin = webTestClient.post()
                .uri("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "userName", "login_user",
                        "password", "Password1!"
                ))
                .exchange()
                .expectStatus().isOk()
                .expectBody(Map.class)
                .returnResult()
                .getResponseBody();
        assertThat(reLogin).isNotNull();
        String adminAccessToken = (String) reLogin.get("accessToken");

        webTestClient.mutate()
                .defaultHeaders(headers -> headers.setBearerAuth(adminAccessToken))
                .build()
                .get()
                .uri("/api/users/me")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.role").isEqualTo("ADMIN");

        webTestClient.get()
                .uri("/api/users/{id}", userId)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.password").doesNotExist()
                .jsonPath("$.passwordHash").doesNotExist();
    }

    @Test
    void onlyAdminCanCreateUsers() {
        Long ordinaryUserId = createUser("ordinary_user_check", "ordinary@example.com");
        String userToken = JwtSupport.encode(
                jwtRsaKey,
                new AuthenticatedUser(ordinaryUserId, "ordinary_user_check", Role.USER),
                Duration.ofHours(1)
        );

        webTestClient.mutate()
                .defaultHeaders(headers -> headers.setBearerAuth(userToken))
                .build()
                .post()
                .uri("/api/users")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "userName", "forbidden_user",
                        "email", "forbidden@example.com",
                        "password", "Password1!",
                        "role", Role.USER.name()
                ))
                .exchange()
                .expectStatus().isForbidden();
    }

    @Test
    void protectedEndpointRejectsRequestWithoutToken() {
        webTestClient.mutate()
                .defaultHeaders(headers -> headers.remove(HttpHeaders.AUTHORIZATION))
                .build()
                .get()
                .uri("/api/users")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectBody()
                .jsonPath("$.error").isEqualTo("Требуется действующий JWT-токен");
    }

    @Test
    void jwksEndpointExposesOnlyPublicKeyAndIsPermittedWithoutAuth() {
        webTestClient.mutate()
                .defaultHeaders(headers -> headers.remove(HttpHeaders.AUTHORIZATION))
                .build()
                .get()
                .uri("/.well-known/jwks.json")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.keys[0].kty").isEqualTo("RSA")
                .jsonPath("$.keys[0].kid").isEqualTo(jwtRsaKey.getKeyID())
                .jsonPath("$.keys[0].n").isNotEmpty()
                .jsonPath("$.keys[0].e").isNotEmpty()
                .jsonPath("$.keys[0].d").doesNotExist()
                .jsonPath("$.keys[0].p").doesNotExist()
                .jsonPath("$.keys[0].q").doesNotExist();
    }

    @Test
    void currentUserProfileAndPasswordChangeWorkWithoutLeakingPassword() {
        Long userId = createUser("profile_user", "profile@example.com");

        @SuppressWarnings("unchecked")
        Map<String, Object> loginResult = webTestClient.mutate()
                .defaultHeaders(headers -> headers.remove(HttpHeaders.AUTHORIZATION))
                .build()
                .post()
                .uri("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("userName", "profile_user", "password", "Password1!"))
                .exchange()
                .expectStatus().isOk()
                .expectBody(Map.class)
                .returnResult()
                .getResponseBody();

        assertThat(loginResult).isNotNull();
        String userToken = (String) loginResult.get("accessToken");
        WebTestClient userClient = webTestClient.mutate()
                .defaultHeaders(headers -> headers.setBearerAuth(userToken))
                .build();

        userClient.get()
                .uri("/api/users/me")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().doesNotExist(HttpHeaders.SET_COOKIE)
                .expectBody()
                .jsonPath("$.id").isEqualTo(userId.intValue())
                .jsonPath("$.userName").isEqualTo("profile_user")
                .jsonPath("$.email").isEqualTo("profile@example.com")
                .jsonPath("$.role").isEqualTo("USER")
                .jsonPath("$.password").doesNotExist()
                .jsonPath("$.passwordHash").doesNotExist();

        userClient.put()
                .uri("/api/users/me/password")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "currentPassword", "WrongPass1!",
                        "newPassword", "NewStrongPass2!"
                ))
                .exchange()
                .expectStatus().isUnauthorized();

        userClient.put()
                .uri("/api/users/me/password")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "currentPassword", "Password1!",
                        "newPassword", "NewStrongPass2!"
                ))
                .exchange()
                .expectStatus().isNoContent();

        // После смены пароля прежний accessToken немедленно отзывается (увеличена tokenVersion)
        userClient.get()
                .uri("/api/users/me")
                .exchange()
                .expectStatus().isUnauthorized();

        webTestClient.mutate()
                .defaultHeaders(headers -> headers.remove(HttpHeaders.AUTHORIZATION))
                .build()
                .post()
                .uri("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("userName", "profile_user", "password", "Password1!"))
                .exchange()
                .expectStatus().isUnauthorized();

        webTestClient.mutate()
                .defaultHeaders(headers -> headers.remove(HttpHeaders.AUTHORIZATION))
                .build()
                .post()
                .uri("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("userName", "profile_user", "password", "NewStrongPass2!"))
                .exchange()
                .expectStatus().isOk();
    }

    @Test
    void userCanMarkOwnNotificationReadButCannotModifyContent() {
        Long userId = createUser("notif_owner", "notif_owner@example.com");

        @SuppressWarnings("unchecked")
        Map<String, Object> created = webTestClient.post()
                .uri("/api/notifications")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "userId", userId,
                        "title", "System notice",
                        "message", "Original message"
                ))
                .exchange()
                .expectStatus().isCreated()
                .expectBody(Map.class)
                .returnResult()
                .getResponseBody();

        assertThat(created).isNotNull();
        Long notificationId = ((Number) created.get("id")).longValue();

        String userToken = JwtSupport.encode(
                jwtRsaKey,
                new AuthenticatedUser(userId, "notif_owner", Role.USER),
                Duration.ofHours(1)
        );
        WebTestClient userClient = webTestClient.mutate()
                .defaultHeaders(headers -> headers.setBearerAuth(userToken))
                .build();

        userClient.put()
                .uri("/api/notifications/{id}", notificationId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "title", "Tampered",
                        "message", "Original message",
                        "read", true
                ))
                .exchange()
                .expectStatus().isForbidden();

        userClient.put()
                .uri("/api/notifications/{id}", notificationId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "title", "System notice",
                        "message", "Original message",
                        "read", true
                ))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.read").isEqualTo(true);

        Long otherUserId = createUser("other_notif_user", "other_notif@example.com");
        String otherUserToken = JwtSupport.encode(
                jwtRsaKey,
                new AuthenticatedUser(otherUserId, "other_notif_user", Role.USER),
                Duration.ofHours(1)
        );
        webTestClient.mutate()
                .defaultHeaders(headers -> headers.setBearerAuth(otherUserToken))
                .build()
                .get()
                .uri("/api/notifications/{id}", notificationId)
                .exchange()
                .expectStatus().isForbidden();
    }

    @Test
    void adminCanDisableOrLockAccountBlockingLoginAndRefresh() {
        Long userId = createUser("status_user", "status@example.com");

        @SuppressWarnings("unchecked")
        Map<String, Object> loginResult = webTestClient.mutate()
                .defaultHeaders(headers -> headers.remove(HttpHeaders.AUTHORIZATION))
                .build()
                .post()
                .uri("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("userName", "status_user", "password", "Password1!"))
                .exchange()
                .expectStatus().isOk()
                .expectBody(Map.class)
                .returnResult()
                .getResponseBody();
        assertThat(loginResult).isNotNull();
        String refreshToken = (String) loginResult.get("refreshToken");
        String accessToken = (String) loginResult.get("accessToken");

        // Обычный USER не может менять статус активности/блокировки
        webTestClient.mutate()
                .defaultHeaders(headers -> headers.setBearerAuth(accessToken))
                .build()
                .put()
                .uri("/api/users/{id}/status", userId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("enabled", false, "locked", true))
                .exchange()
                .expectStatus().isForbidden();

        // ADMIN блокирует и отключает пользователя
        webTestClient.put()
                .uri("/api/users/{id}/status", userId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("enabled", false, "locked", true))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.enabled").isEqualTo(false)
                .jsonPath("$.locked").isEqualTo(true);

        // Ранее выданный accessToken сразу же отклоняется
        webTestClient.mutate()
                .defaultHeaders(headers -> headers.setBearerAuth(accessToken))
                .build()
                .get()
                .uri("/api/users/me")
                .exchange()
                .expectStatus().isUnauthorized();

        webTestClient.mutate()
                .defaultHeaders(headers -> headers.remove(HttpHeaders.AUTHORIZATION))
                .build()
                .post()
                .uri("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("userName", "status_user", "password", "Password1!"))
                .exchange()
                .expectStatus().isUnauthorized();

        webTestClient.mutate()
                .defaultHeaders(headers -> headers.remove(HttpHeaders.AUTHORIZATION))
                .build()
                .post()
                .uri("/api/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("refreshToken", refreshToken))
                .exchange()
                .expectStatus().isUnauthorized();

        // Разблокировка восстанавливает вход, но старые access/refresh токены остаются отозванными
        webTestClient.put()
                .uri("/api/users/{id}/status", userId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("enabled", true, "locked", false))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.enabled").isEqualTo(true)
                .jsonPath("$.locked").isEqualTo(false);

        webTestClient.mutate()
                .defaultHeaders(headers -> headers.setBearerAuth(accessToken))
                .build()
                .get()
                .uri("/api/users/me")
                .exchange()
                .expectStatus().isUnauthorized();

        webTestClient.mutate()
                .defaultHeaders(headers -> headers.remove(HttpHeaders.AUTHORIZATION))
                .build()
                .post()
                .uri("/api/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("refreshToken", refreshToken))
                .exchange()
                .expectStatus().isUnauthorized();

        webTestClient.mutate()
                .defaultHeaders(headers -> headers.remove(HttpHeaders.AUTHORIZATION))
                .build()
                .post()
                .uri("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("userName", "status_user", "password", "Password1!"))
                .exchange()
                .expectStatus().isOk();
    }

    @Test
    void deletedAndRoleUpdatedUserAccessTokenIsImmediatelyRejected() {
        Long userId = createUser("token_victim", "victim@example.com");

        @SuppressWarnings("unchecked")
        Map<String, Object> loginResult = webTestClient.mutate()
                .defaultHeaders(headers -> headers.remove(HttpHeaders.AUTHORIZATION))
                .build()
                .post()
                .uri("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("userName", "token_victim", "password", "Password1!"))
                .exchange()
                .expectStatus().isOk()
                .expectBody(Map.class)
                .returnResult()
                .getResponseBody();
        assertThat(loginResult).isNotNull();
        String oldAccessToken = (String) loginResult.get("accessToken");
        String refreshToken = (String) loginResult.get("refreshToken");

        webTestClient.mutate()
                .defaultHeaders(headers -> headers.setBearerAuth(oldAccessToken))
                .build()
                .get()
                .uri("/api/users/me")
                .exchange()
                .expectStatus().isOk();

        // Смена роли поднимает tokenVersion — прежние access и refresh недействительны
        webTestClient.put()
                .uri("/api/users/{id}", userId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "userName", "token_victim",
                        "email", "victim@example.com",
                        "role", Role.ADMIN.name()
                ))
                .exchange()
                .expectStatus().isOk();

        webTestClient.mutate()
                .defaultHeaders(headers -> headers.setBearerAuth(oldAccessToken))
                .build()
                .get()
                .uri("/api/users/me")
                .exchange()
                .expectStatus().isUnauthorized();

        webTestClient.mutate()
                .defaultHeaders(headers -> headers.remove(HttpHeaders.AUTHORIZATION))
                .build()
                .post()
                .uri("/api/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("refreshToken", refreshToken))
                .exchange()
                .expectStatus().isUnauthorized();

        @SuppressWarnings("unchecked")
        Map<String, Object> reLogin = webTestClient.post()
                .uri("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "userName", "token_victim",
                        "password", "Password1!"
                ))
                .exchange()
                .expectStatus().isOk()
                .expectBody(Map.class)
                .returnResult()
                .getResponseBody();
        assertThat(reLogin).isNotNull();
        String adminAccessToken = (String) reLogin.get("accessToken");
        String adminRefreshToken = (String) reLogin.get("refreshToken");

        // Удаление пользователя мгновенно отзывает актуальный accessToken и refreshToken
        webTestClient.delete()
                .uri("/api/users/{id}", userId)
                .exchange()
                .expectStatus().isNoContent();

        webTestClient.mutate()
                .defaultHeaders(headers -> headers.setBearerAuth(adminAccessToken))
                .build()
                .get()
                .uri("/api/users/me")
                .exchange()
                .expectStatus().isUnauthorized();

        webTestClient.mutate()
                .defaultHeaders(headers -> headers.remove(HttpHeaders.AUTHORIZATION))
                .build()
                .post()
                .uri("/api/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("refreshToken", adminRefreshToken))
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void logoutRevokesRefreshTokenAndRepositoryDeletesExpiredTokens() {
        Long userId = createUser("logout_user", "logout@example.com");

        @SuppressWarnings("unchecked")
        Map<String, Object> loginResult = webTestClient.mutate()
                .defaultHeaders(headers -> headers.remove(HttpHeaders.AUTHORIZATION))
                .build()
                .post()
                .uri("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("userName", "logout_user", "password", "Password1!"))
                .exchange()
                .expectStatus().isOk()
                .expectBody(Map.class)
                .returnResult()
                .getResponseBody();
        assertThat(loginResult).isNotNull();
        String accessToken = (String) loginResult.get("accessToken");
        String refreshToken = (String) loginResult.get("refreshToken");

        Jwt decodedRefresh = jwtDecoder.decode(refreshToken).block();
        assertThat(decodedRefresh).isNotNull();
        String refreshJti = decodedRefresh.getId();
        assertThat(UUID.fromString(refreshJti)).isNotNull();

        // Logout с access-токеном вместо refresh-токена отклоняется
        webTestClient.mutate()
                .defaultHeaders(headers -> headers.remove(HttpHeaders.AUTHORIZATION))
                .build()
                .post()
                .uri("/api/auth/logout")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("refreshToken", accessToken))
                .exchange()
                .expectStatus().isUnauthorized();

        // Корректный logout погашает refreshToken в БД (идемпотентно)
        webTestClient.mutate()
                .defaultHeaders(headers -> headers.remove(HttpHeaders.AUTHORIZATION))
                .build()
                .post()
                .uri("/api/auth/logout")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("refreshToken", refreshToken))
                .exchange()
                .expectStatus().isNoContent();

        webTestClient.mutate()
                .defaultHeaders(headers -> headers.remove(HttpHeaders.AUTHORIZATION))
                .build()
                .post()
                .uri("/api/auth/logout")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("refreshToken", refreshToken))
                .exchange()
                .expectStatus().isNoContent();

        assertThat(revokedRefreshTokenRepository.existsById(refreshJti)).isTrue();

        // Использование погашенного после logout refreshToken невозможно
        webTestClient.mutate()
                .defaultHeaders(headers -> headers.remove(HttpHeaders.AUTHORIZATION))
                .build()
                .post()
                .uri("/api/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("refreshToken", refreshToken))
                .exchange()
                .expectStatus().isUnauthorized();

        // Очистка просроченных записей через @Query удаляет только истёкшие refresh-токены
        String expiredJti = UUID.randomUUID().toString();
        revokedRefreshTokenRepository.saveAndFlush(new RevokedRefreshToken(
                expiredJti,
                userId,
                Instant.now().minusSeconds(60),
                Instant.now().minusSeconds(120)
        ));

        int deleted = revokedRefreshTokenRepository.deleteAllExpiredBefore(Instant.now());
        assertThat(deleted).isGreaterThanOrEqualTo(1);
        assertThat(revokedRefreshTokenRepository.existsById(expiredJti)).isFalse();
        assertThat(revokedRefreshTokenRepository.existsById(refreshJti)).isTrue();
    }

    @SuppressWarnings("unchecked")
    private Long createUser(String userName, String email) {
        Map<String, Object> created = webTestClient.post()
                .uri("/api/users")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "userName", userName,
                        "email", email,
                        "password", "Password1!",
                        "role", Role.USER.name()
                ))
                .exchange()
                .expectStatus().isCreated()
                .expectBody(Map.class)
                .returnResult()
                .getResponseBody();

        assertThat(created).isNotNull();
        return ((Number) created.get("id")).longValue();
    }
}
