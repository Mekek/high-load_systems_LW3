package ifmo.poster.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import com.nimbusds.jose.jwk.RSAKey;
import ifmo.poster.contracts.enums.EventStatus;
import ifmo.poster.contracts.enums.OrderStatus;
import ifmo.poster.contracts.enums.Role;
import ifmo.poster.contracts.event.EventBriefDto;
import ifmo.poster.contracts.event.ReserveTicketsRequest;
import ifmo.poster.contracts.event.TicketReservationDto;
import ifmo.poster.contracts.user.UserDto;
import ifmo.poster.order.client.EventClient;
import ifmo.poster.order.client.UserClient;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.Duration;
import ifmo.poster.security.AuthenticatedUser;
import ifmo.poster.security.JwtSupport;
import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.springframework.http.HttpHeaders;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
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
class OrderApiIT {

    private static final RSAKey TEST_RSA_KEY = JwtSupport.generateRsaKey("order-test-key");
    private static final ConcurrentMap<Long, String> USER_RESPONSES = new ConcurrentHashMap<>();

    static MockWebServer userAuthServer;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse(PostgresTestImage.resolve())
    );

    @BeforeAll
    static void startUserAuthServer() throws IOException {
        userAuthServer = new MockWebServer();
        userAuthServer.start();
        userAuthServer.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                if (!"test-internal-token".equals(request.getHeader(JwtSupport.INTERNAL_TOKEN_HEADER))) {
                    return new MockResponse().setResponseCode(403);
                }
                String path = request.getPath();
                if (path != null && path.startsWith("/internal/users/")) {
                    long id = Long.parseLong(path.substring("/internal/users/".length()));
                    String body = USER_RESPONSES.get(id);
                    if (body == null) {
                        return new MockResponse().setResponseCode(404);
                    }
                    return new MockResponse()
                            .setResponseCode(200)
                            .addHeader("Content-Type", "application/json")
                            .setBody(body);
                }
                return new MockResponse().setResponseCode(404);
            }
        });
    }

    @AfterAll
    static void stopUserAuthServer() throws IOException {
        if (userAuthServer != null) {
            userAuthServer.shutdown();
        }
    }

    @DynamicPropertySource
    static void registerJwtPublicKey(DynamicPropertyRegistry registry) {
        registry.add("security.jwt.jwk-set-uri", () -> "");
        registry.add("security.jwt.public-key",
                () -> JwtSupport.encodePublicKeyPem(TEST_RSA_KEY));
        registry.add("security.internal.user-service-url",
                () -> userAuthServer.url("/").toString().replaceAll("/$", ""));
    }

    @Autowired
    WebTestClient webTestClient;

    @MockitoBean
    UserClient userClient;

    @MockitoBean
    EventClient eventClient;

    @BeforeEach
    void stubDependencies() {
        USER_RESPONSES.clear();
        registerUserStatus(100L, "test-supervisor", Role.SUPERVISOR, true, false, 0L);
        registerUserStatus(1L, "buyer01", Role.USER, true, false, 0L);
        registerUserStatus(2L, "catalog_admin", Role.ADMIN, true, false, 0L);
        registerUserStatus(999L, "other_buyer", Role.USER, true, false, 0L);

        String token = JwtSupport.encode(
                TEST_RSA_KEY,
                new AuthenticatedUser(100L, "test-supervisor", Role.SUPERVISOR),
                Duration.ofHours(1)
        );
        webTestClient = webTestClient.mutate()
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
        when(userClient.getById(1L)).thenReturn(new UserDto(1L, "buyer01", "buyer@example.com", Role.USER));
        when(eventClient.getById(10L)).thenReturn(Mono.just(new EventBriefDto(
                10L,
                "Show",
                "Arena",
                LocalDateTime.now().plusDays(3),
                EventStatus.ACTIVE
        )));
        when(eventClient.reserve(any(ReserveTicketsRequest.class))).thenAnswer(invocation -> {
            ReserveTicketsRequest request = invocation.getArgument(0);
            return Mono.just(new TicketReservationDto(
                    UUID.randomUUID().toString(),
                    request.eventId(),
                    request.ticketTypeId(),
                    request.quantity(),
                    new BigDecimal("2000.00"),
                    List.of(100L, 101L)
            ));
        });
        when(eventClient.cancelReservation(any())).thenReturn(Mono.empty());
    }

    @Test
    void createConfirmAndListOrders() {
        @SuppressWarnings("unchecked")
        Map<String, Object> created = webTestClient.post()
                .uri("/api/orders")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "userId", 1,
                        "items", List.of(Map.of(
                                "eventId", 10,
                                "ticketTypeId", 1,
                                "quantity", 2
                        ))
                ))
                .exchange()
                .expectStatus().isCreated()
                .expectBody(Map.class)
                .returnResult()
                .getResponseBody();

        assertThat(created).isNotNull();
        Long orderId = ((Number) created.get("id")).longValue();
        assertThat(created.get("status")).isEqualTo(OrderStatus.PENDING.name());

        webTestClient.get()
                .uri("/api/orders/{id}", orderId)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.items.length()").isEqualTo(1)
                .jsonPath("$.items[0].tickets.length()").isEqualTo(2);

        webTestClient.put()
                .uri("/api/orders/{id}/status", orderId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("status", OrderStatus.CONFIRMED.name()))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("CONFIRMED");

        webTestClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/orders")
                        .queryParam("userId", 1)
                        .queryParam("page", 0)
                        .queryParam("size", 10)
                        .build())
                .exchange()
                .expectStatus().isOk()
                .expectHeader().exists("X-Total-Count")
                .expectBody()
                .jsonPath("$.length()").value(size -> assertThat((Integer) size).isGreaterThanOrEqualTo(1));

        webTestClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/tickets")
                        .queryParam("eventId", 10)
                        .queryParam("page", 0)
                        .queryParam("size", 10)
                        .build())
                .exchange()
                .expectStatus().isOk()
                .expectHeader().exists("X-Total-Count");
    }

    @Test
    void cancelPendingOrderCompensatesReservation() {
        String reservationId = UUID.randomUUID().toString();
        when(eventClient.reserve(any(ReserveTicketsRequest.class))).thenReturn(Mono.just(new TicketReservationDto(
                reservationId,
                10L,
                1L,
                1,
                new BigDecimal("2000.00"),
                List.of(1L)
        )));
        when(eventClient.cancelReservation(eq(reservationId))).thenReturn(Mono.empty());

        @SuppressWarnings("unchecked")
        Map<String, Object> created = webTestClient.post()
                .uri("/api/orders")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "userId", 1,
                        "items", List.of(Map.of(
                                "eventId", 10,
                                "ticketTypeId", 1,
                                "quantity", 1
                        ))
                ))
                .exchange()
                .expectStatus().isCreated()
                .expectBody(Map.class)
                .returnResult()
                .getResponseBody();

        Long orderId = ((Number) created.get("id")).longValue();

        webTestClient.put()
                .uri("/api/orders/{id}/status", orderId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("status", OrderStatus.CANCELLED.name()))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("CANCELLED");

        org.mockito.Mockito.verify(eventClient).cancelReservation(eq(reservationId));
    }

    @Test
    void bulkCreateOrdersAndClearDatabase() {
        webTestClient.post()
                .uri("/api/orders/bulk")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "orders", List.of(
                                Map.of(
                                        "userId", 1,
                                        "items", List.of(Map.of(
                                                "eventId", 10,
                                                "ticketTypeId", 1,
                                                "quantity", 1
                                        ))
                                ),
                                Map.of(
                                        "userId", 1,
                                        "items", List.of(Map.of(
                                                "eventId", 10,
                                                "ticketTypeId", 1,
                                                "quantity", 2
                                        ))
                                )
                        )
                ))
                .exchange()
                .expectStatus().isCreated()
                .expectBody()
                .jsonPath("$.length()").isEqualTo(2)
                .jsonPath("$[0].status").isEqualTo(OrderStatus.PENDING.name())
                .jsonPath("$[1].items[0].quantity").isEqualTo(2);

        webTestClient.delete()
                .uri("/api/orders/data")
                .exchange()
                .expectStatus().isNoContent();

        webTestClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/orders")
                        .queryParam("page", 0)
                        .queryParam("size", 20)
                        .build())
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Total-Count", "0")
                .expectBody()
                .jsonPath("$.length()").isEqualTo(0);
    }

    @Test
    void rejectsEmptyBulkCreateOrders() {
        webTestClient.post()
                .uri("/api/orders/bulk")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("orders", List.of()))
                .exchange()
                .expectStatus().isBadRequest();
    }

    @Test
    void enforcesRouteAndRoleAuthorizationAndTicketStatusFilter() {
        webTestClient.mutate()
                .defaultHeaders(headers -> headers.remove(HttpHeaders.AUTHORIZATION))
                .build()
                .get()
                .uri("/api/orders")
                .exchange()
                .expectStatus().isUnauthorized();

        String refreshToken = JwtSupport.encodeRefresh(
                TEST_RSA_KEY,
                new AuthenticatedUser(1L, "buyer01", Role.USER),
                Duration.ofHours(1)
        );
        webTestClient.mutate()
                .defaultHeaders(headers -> headers.setBearerAuth(refreshToken))
                .build()
                .get()
                .uri("/api/orders")
                .exchange()
                .expectStatus().isUnauthorized();

        WebTestClient adminClient = clientWithRole(2L, "catalog_admin", Role.ADMIN);
        adminClient.post()
                .uri("/api/orders")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "userId", 2,
                        "items", List.of(Map.of("eventId", 10, "ticketTypeId", 1, "quantity", 1))
                ))
                .exchange()
                .expectStatus().isForbidden();

        WebTestClient userClientToken = clientWithRole(1L, "buyer01", Role.USER);
        @SuppressWarnings("unchecked")
        Map<String, Object> created = userClientToken.post()
                .uri("/api/orders")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "userId", 1,
                        "items", List.of(Map.of("eventId", 10, "ticketTypeId", 1, "quantity", 1))
                ))
                .exchange()
                .expectStatus().isCreated()
                .expectBody(Map.class)
                .returnResult()
                .getResponseBody();

        assertThat(created).isNotNull();
        Long orderId = ((Number) created.get("id")).longValue();

        clientWithRole(999L, "other_buyer", Role.USER).get()
                .uri("/api/orders/{id}", orderId)
                .exchange()
                .expectStatus().isForbidden();

        userClientToken.put()
                .uri("/api/orders/{id}/status", orderId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("status", OrderStatus.CONFIRMED.name()))
                .exchange()
                .expectStatus().isForbidden();

        webTestClient.put()
                .uri("/api/orders/{id}/status", orderId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("status", OrderStatus.CONFIRMED.name()))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("CONFIRMED");

        webTestClient.put()
                .uri("/api/orders/{id}/status", orderId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("status", OrderStatus.CANCELLED.name()))
                .exchange()
                .expectStatus().isEqualTo(409);

        org.mockito.Mockito.verify(eventClient, org.mockito.Mockito.never()).cancelReservation(any());

        webTestClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/tickets")
                        .queryParam("status", "SOLD")
                        .queryParam("page", 0)
                        .queryParam("size", 10)
                        .build())
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$[0].status").isEqualTo("SOLD");
    }

    private WebTestClient clientWithRole(Long id, String userName, Role role) {
        String token = JwtSupport.encode(
                TEST_RSA_KEY,
                new AuthenticatedUser(id, userName, role),
                Duration.ofHours(1)
        );
        return webTestClient.mutate()
                .defaultHeaders(headers -> headers.setBearerAuth(token))
                .build();
    }

    @Test
    void rejectsAccessTokenWhenUserServiceReportsDeletedDisabledLockedOrRevoked() {
        WebTestClient userClient = clientWithRole(1L, "buyer01", Role.USER);
        userClient.get()
                .uri("/api/orders")
                .exchange()
                .expectStatus().isOk();

        USER_RESPONSES.remove(1L);
        userClient.get()
                .uri("/api/orders")
                .exchange()
                .expectStatus().isUnauthorized();

        registerUserStatus(1L, "buyer01", Role.USER, false, false, 0L);
        userClient.get()
                .uri("/api/orders")
                .exchange()
                .expectStatus().isUnauthorized();

        registerUserStatus(1L, "buyer01", Role.USER, true, true, 0L);
        userClient.get()
                .uri("/api/orders")
                .exchange()
                .expectStatus().isUnauthorized();

        registerUserStatus(1L, "buyer01", Role.USER, true, false, 1L);
        userClient.get()
                .uri("/api/orders")
                .exchange()
                .expectStatus().isUnauthorized();
    }

    private static void registerUserStatus(
            Long id,
            String userName,
            Role role,
            boolean enabled,
            boolean locked,
            long tokenVersion
    ) {
        USER_RESPONSES.put(id, """
                {"id":%d,"userName":"%s","email":"%s@example.com","role":"%s","enabled":%s,"locked":%s,"tokenVersion":%d}
                """.formatted(id, userName, userName, role.name(), enabled, locked, tokenVersion));
    }
}
