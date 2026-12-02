package ifmo.poster.event;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.jwk.RSAKey;
import ifmo.poster.contracts.enums.EventStatus;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import java.time.Duration;
import ifmo.poster.contracts.enums.Role;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import ifmo.poster.contracts.support.PostgresTestImage;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.liquibase.enabled=true"
)
@ActiveProfiles("test")
@AutoConfigureWebTestClient(timeout = "30s")
@Testcontainers
class EventApiIT {

    private static final RSAKey TEST_RSA_KEY = JwtSupport.generateRsaKey("event-test-key");
    private static final ConcurrentMap<Long, String> USER_RESPONSES = new ConcurrentHashMap<>();

    static MockWebServer userServiceServer;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse(PostgresTestImage.resolve())
    );

    @BeforeAll
    static void startUserServiceServer() throws IOException {
        userServiceServer = new MockWebServer();
        userServiceServer.start();
        userServiceServer.setDispatcher(new Dispatcher() {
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
    static void stopUserServiceServer() throws IOException {
        if (userServiceServer != null) {
            userServiceServer.shutdown();
        }
    }

    @DynamicPropertySource
    static void registerJwtPublicKey(DynamicPropertyRegistry registry) {
        registry.add("security.jwt.jwk-set-uri", () -> "");
        registry.add("security.jwt.public-key",
                () -> JwtSupport.encodePublicKeyPem(TEST_RSA_KEY));
        registry.add("security.internal.user-service-url",
                () -> userServiceServer.url("/").toString().replaceAll("/$", ""));
    }

    @Autowired
    WebTestClient webTestClient;

    @BeforeEach
    void authorizeAsSupervisor() {
        USER_RESPONSES.clear();
        registerUserStatus(1L, "test-supervisor", Role.SUPERVISOR, true, false, 0L);
        registerUserStatus(50L, "ordinary_user", Role.USER, true, false, 0L);
        registerUserStatus(51L, "catalog_admin", Role.ADMIN, true, false, 0L);
        registerUserStatus(52L, "event_censor", Role.CENSOR, true, false, 0L);
        registerUserStatus(999L, "other_user", Role.USER, true, false, 0L);

        String token = JwtSupport.encode(
                TEST_RSA_KEY,
                new AuthenticatedUser(1L, "test-supervisor", Role.SUPERVISOR),
                Duration.ofHours(1)
        );
        webTestClient = webTestClient.mutate()
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
    }

    @Test
    void eventCrudWithCursorPaginationAndTags() {
        Long eventId = createEvent("Concert", EventStatus.PENDING, List.of("music", "live"));

        webTestClient.get()
                .uri("/api/events/{id}", eventId)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.eventName").isEqualTo("Concert")
                .jsonPath("$.tags.length()").isEqualTo(2);

        webTestClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/events")
                        .queryParam("afterId", 0)
                        .queryParam("limit", 10)
                        .build())
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$").isArray()
                .jsonPath("$[0].id").exists();

        webTestClient.put()
                .uri("/api/events/{id}", eventId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "eventName", "Concert Updated",
                        "description", "Updated description",
                        "location", "Hall 2",
                        "dateTime", LocalDateTime.now().plusDays(2).toString(),
                        "status", EventStatus.ACTIVE.name(),
                        "tagNames", List.of("music")
                ))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.eventName").isEqualTo("Concert Updated")
                .jsonPath("$.status").isEqualTo("ACTIVE")
                .jsonPath("$.tags.length()").isEqualTo(1);

        webTestClient.delete()
                .uri("/api/events/{id}", eventId)
                .exchange()
                .expectStatus().isNoContent();
    }

    @Test
    void listSeatsForEventWithAvailabilityFilter() {
        Long eventId = createEvent("Seats Showcase", EventStatus.ACTIVE, List.of("demo"));
        Long ticketTypeId = ticketTypeIdByName("VIP");

        webTestClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/events/{eventId}/seats")
                        .queryParam("page", 0)
                        .queryParam("size", 10)
                        .build(eventId))
                .exchange()
                .expectStatus().isOk()
                .expectHeader().exists("X-Total-Count")
                .expectBody()
                .jsonPath("$").isArray()
                .jsonPath("$[0].eventId").isEqualTo(eventId.intValue())
                .jsonPath("$[0].available").isEqualTo(true);

        webTestClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/events/{eventId}/seats")
                        .queryParam("ticketTypeId", ticketTypeId)
                        .queryParam("availableOnly", true)
                        .queryParam("page", 0)
                        .queryParam("size", 5)
                        .build(eventId))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.length()").isEqualTo(5)
                .jsonPath("$[0].ticketTypeId").isEqualTo(ticketTypeId.intValue())
                .jsonPath("$[0].available").isEqualTo(true);

        webTestClient.post()
                .uri("/internal/events/reservations")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "eventId", eventId,
                        "ticketTypeId", ticketTypeId,
                        "quantity", 2
                ))
                .exchange()
                .expectStatus().isForbidden();

        webTestClient.post()
                .uri("/internal/events/reservations")
                .header(JwtSupport.INTERNAL_TOKEN_HEADER, "test-internal-token")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "eventId", eventId,
                        "ticketTypeId", ticketTypeId,
                        "quantity", 2
                ))
                .exchange()
                .expectStatus().isCreated();

        String availableCount = webTestClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/events/{eventId}/seats")
                        .queryParam("ticketTypeId", ticketTypeId)
                        .queryParam("availableOnly", true)
                        .queryParam("page", 0)
                        .queryParam("size", 50)
                        .build(eventId))
                .exchange()
                .expectStatus().isOk()
                .expectHeader().exists("X-Total-Count")
                .returnResult(Void.class)
                .getResponseHeaders()
                .getFirst("X-Total-Count");

        assertThat(availableCount).isNotBlank();
        // default-seats-per-ticket-type=20, после reserve(2) свободных VIP остаётся 18
        assertThat(Long.parseLong(availableCount)).isEqualTo(18L);
    }

    @Test
    void reserveAndCancelTicketsForActiveEvent() {
        Long eventId = createEvent("Festival", EventStatus.ACTIVE, List.of("fest"));
        // VIP уже создан Liquibase seed (004), повторный POST даёт 409
        Long ticketTypeId = ticketTypeIdByName("VIP");

        @SuppressWarnings("unchecked")
        Map<String, Object> reservation = webTestClient.post()
                .uri("/internal/events/reservations")
                .header(JwtSupport.INTERNAL_TOKEN_HEADER, "test-internal-token")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "eventId", eventId,
                        "ticketTypeId", ticketTypeId,
                        "quantity", 2
                ))
                .exchange()
                .expectStatus().isCreated()
                .expectBody(Map.class)
                .returnResult()
                .getResponseBody();

        assertThat(reservation).isNotNull();
        String reservationId = (String) reservation.get("reservationId");
        assertThat(reservationId).isNotBlank();
        assertThat((List<?>) reservation.get("ticketIds")).hasSize(2);

        webTestClient.get()
                .uri("/internal/events/{id}", eventId)
                .header(JwtSupport.INTERNAL_TOKEN_HEADER, "test-internal-token")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.name").isEqualTo("Festival");

        webTestClient.delete()
                .uri("/internal/events/reservations/{reservationId}", reservationId)
                .header(JwtSupport.INTERNAL_TOKEN_HEADER, "test-internal-token")
                .exchange()
                .expectStatus().isNoContent();
    }

    @Test
    void registrationListExposesTotalCount() {
        Long eventId = createEvent("Meetup", EventStatus.ACTIVE, List.of());

        @SuppressWarnings("unchecked")
        Map<String, Object> registration = webTestClient.post()
                .uri("/api/registrations")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "userId", 42,
                        "eventId", eventId,
                        "status", "CONFIRMED"
                ))
                .exchange()
                .expectStatus().isCreated()
                .expectBody(Map.class)
                .returnResult()
                .getResponseBody();
        assertThat(registration).isNotNull();
        Long registrationId = ((Number) registration.get("id")).longValue();

        webTestClient.get()
                .uri("/api/registrations/{id}", registrationId)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.userId").isEqualTo(42);

        clientWithRole(999L, "other_user", Role.USER).get()
                .uri("/api/registrations/{id}", registrationId)
                .exchange()
                .expectStatus().isForbidden();

        webTestClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/registrations")
                        .queryParam("eventId", eventId)
                        .queryParam("page", 0)
                        .queryParam("size", 10)
                        .build())
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Total-Count", "1");

        webTestClient.put()
                .uri("/api/registrations/{id}", registrationId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("status", "CANCELED"))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("CANCELED");

        webTestClient.delete()
                .uri("/api/registrations/{id}", registrationId)
                .exchange()
                .expectStatus().isNoContent();
    }

    @Test
    void tagAndTicketTypeCrud() {
        @SuppressWarnings("unchecked")
        Map<String, Object> tag = webTestClient.post()
                .uri("/api/tags")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("name", "jazz"))
                .exchange()
                .expectStatus().isCreated()
                .expectBody(Map.class)
                .returnResult()
                .getResponseBody();
        assertThat(tag).isNotNull();
        Long tagId = ((Number) tag.get("id")).longValue();

        webTestClient.get()
                .uri("/api/tags/{id}", tagId)
                .exchange()
                .expectStatus().isOk();

        webTestClient.get()
                .uri(uriBuilder -> uriBuilder.path("/api/tags").queryParam("page", 0).queryParam("size", 10).build())
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$").isArray();

        webTestClient.put()
                .uri("/api/tags/{id}", tagId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("name", "blues"))
                .exchange()
                .expectStatus().isOk();

        Long ticketTypeId = createTicketType("EARLY_BIRD");
        webTestClient.get()
                .uri("/api/ticket-types/{id}", ticketTypeId)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.price").exists();

        webTestClient.get()
                .uri(uriBuilder -> uriBuilder.path("/api/ticket-types").queryParam("page", 0).queryParam("size", 10).build())
                .exchange()
                .expectStatus().isOk();

        webTestClient.put()
                .uri("/api/ticket-types/{id}", ticketTypeId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "typeName", "EARLY_BIRD_PLUS",
                        "price", new BigDecimal("999.00")
                ))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.typeName").isEqualTo("EARLY_BIRD_PLUS");

        webTestClient.delete()
                .uri("/api/ticket-types/{id}", ticketTypeId)
                .exchange()
                .expectStatus().isNoContent();

        webTestClient.delete()
                .uri("/api/tags/{id}", tagId)
                .exchange()
                .expectStatus().isNoContent();
    }

    @Test
    void waitlistCrudAndNotFoundPaths() {
        Long eventId = createEvent("Waitlist Night", EventStatus.ACTIVE, List.of("queue"));
        Long ticketTypeId = ticketTypeIdByName("STANDARD");

        @SuppressWarnings("unchecked")
        Map<String, Object> waitlist = webTestClient.post()
                .uri("/api/ticket-waitlist")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "userId", 7,
                        "eventId", eventId,
                        "ticketTypeId", ticketTypeId,
                        "status", "WAITING"
                ))
                .exchange()
                .expectStatus().isCreated()
                .expectBody(Map.class)
                .returnResult()
                .getResponseBody();
        assertThat(waitlist).isNotNull();
        Long waitlistId = ((Number) waitlist.get("id")).longValue();

        webTestClient.get()
                .uri("/api/ticket-waitlist/{id}", waitlistId)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("WAITING");

        webTestClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/ticket-waitlist")
                        .queryParam("eventId", eventId)
                        .queryParam("page", 0)
                        .queryParam("size", 10)
                        .build())
                .exchange()
                .expectStatus().isOk()
                .expectHeader().exists("X-Total-Count");

        webTestClient.put()
                .uri("/api/ticket-waitlist/{id}", waitlistId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("status", "FULFILLED"))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("FULFILLED");

        webTestClient.delete()
                .uri("/api/ticket-waitlist/{id}", waitlistId)
                .exchange()
                .expectStatus().isNoContent();

        webTestClient.get()
                .uri("/api/events/{id}", 999_999)
                .exchange()
                .expectStatus().isNotFound();

        webTestClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/events")
                        .queryParam("afterId", 0)
                        .queryParam("limit", 5)
                        .queryParam("status", EventStatus.ACTIVE.name())
                        .build())
                .exchange()
                .expectStatus().isOk();
    }

    @Test
    void bulkCreateEventsAndClearDatabase() {
        webTestClient.post()
                .uri("/api/events/bulk")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "events", List.of(
                                Map.of(
                                        "eventName", "Bulk Event A",
                                        "description", "Bulk A",
                                        "location", "Hall A",
                                        "dateTime", LocalDateTime.now().plusDays(1).toString(),
                                        "status", EventStatus.PENDING.name(),
                                        "tagNames", List.of("bulk")
                                ),
                                Map.of(
                                        "eventName", "Bulk Event B",
                                        "description", "Bulk B",
                                        "location", "Hall B",
                                        "dateTime", LocalDateTime.now().plusDays(2).toString(),
                                        "status", EventStatus.ACTIVE.name(),
                                        "tagNames", List.of("bulk")
                                )
                        )
                ))
                .exchange()
                .expectStatus().isCreated()
                .expectBody()
                .jsonPath("$.length()").isEqualTo(2)
                .jsonPath("$[0].eventName").isEqualTo("Bulk Event A")
                .jsonPath("$[1].eventName").isEqualTo("Bulk Event B");

        webTestClient.delete()
                .uri("/api/events/data")
                .exchange()
                .expectStatus().isNoContent();

        webTestClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/events")
                        .queryParam("afterId", 0)
                        .queryParam("limit", 10)
                        .build())
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.length()").isEqualTo(0);

        // восстанавливаем справочники из seed — другие тесты класса на них завязаны
        createTicketType("VIP");
        createTicketType("STANDARD");
    }

    @Test
    void rejectsEmptyBulkCreateEvents() {
        webTestClient.post()
                .uri("/api/events/bulk")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("events", List.of()))
                .exchange()
                .expectStatus().isBadRequest();
    }

    @Test
    void roleBasedVisibilityAndRouteAuthorizationAreEnforced() {
        Long activeEventId = createEvent("Public Active", EventStatus.ACTIVE, List.of("public"));
        Long pendingEventId = createEvent("Hidden Pending", EventStatus.PENDING, List.of("hidden"));
        Long blockedEventId = createEvent("Hidden Blocked", EventStatus.BLOCKED, List.of("hidden"));

        WebTestClient anonymous = webTestClient.mutate()
                .defaultHeaders(headers -> headers.remove(HttpHeaders.AUTHORIZATION))
                .build();
        anonymous.get()
                .uri("/api/events")
                .exchange()
                .expectStatus().isUnauthorized();

        String refreshToken = JwtSupport.encodeRefresh(
                TEST_RSA_KEY,
                new AuthenticatedUser(50L, "ordinary_user", Role.USER),
                Duration.ofHours(1)
        );
        webTestClient.mutate()
                .defaultHeaders(headers -> headers.setBearerAuth(refreshToken))
                .build()
                .get()
                .uri("/api/events")
                .exchange()
                .expectStatus().isUnauthorized();

        WebTestClient userClient = clientWithRole(50L, "ordinary_user", Role.USER);
        userClient.get()
                .uri("/api/events/{id}", activeEventId)
                .exchange()
                .expectStatus().isOk();

        userClient.get()
                .uri("/api/events/{id}", pendingEventId)
                .exchange()
                .expectStatus().isForbidden();

        userClient.get()
                .uri("/api/events/{id}", blockedEventId)
                .exchange()
                .expectStatus().isForbidden();

        userClient.get()
                .uri("/api/events/{eventId}/seats", blockedEventId)
                .exchange()
                .expectStatus().isForbidden();

        userClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/events")
                        .queryParam("status", EventStatus.BLOCKED.name())
                        .build())
                .exchange()
                .expectStatus().isForbidden();

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> userEvents = userClient.get()
                .uri(uriBuilder -> uriBuilder.path("/api/events").queryParam("afterId", 0).queryParam("limit", 50).build())
                .exchange()
                .expectStatus().isOk()
                .expectBody(List.class)
                .returnResult()
                .getResponseBody();
        assertThat(userEvents).isNotEmpty();
        assertThat(userEvents)
                .allSatisfy(item -> assertThat(item.get("status")).isEqualTo(EventStatus.ACTIVE.name()));

        userClient.post()
                .uri("/api/events")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "eventName", "Forbidden",
                        "description", "Desc",
                        "location", "Hall",
                        "dateTime", LocalDateTime.now().plusDays(1).toString(),
                        "status", EventStatus.ACTIVE.name(),
                        "tagNames", List.of()
                ))
                .exchange()
                .expectStatus().isForbidden();

        WebTestClient adminClient = clientWithRole(51L, "catalog_admin", Role.ADMIN);
        adminClient.put()
                .uri("/api/events/{id}/moderation", pendingEventId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("status", EventStatus.ACTIVE.name()))
                .exchange()
                .expectStatus().isForbidden();

        adminClient.post()
                .uri("/api/registrations")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("userId", 51, "eventId", activeEventId, "status", "CONFIRMED"))
                .exchange()
                .expectStatus().isForbidden();

        WebTestClient censorClient = clientWithRole(52L, "event_censor", Role.CENSOR);
        censorClient.get()
                .uri("/api/events/{id}", pendingEventId)
                .exchange()
                .expectStatus().isOk();

        censorClient.put()
                .uri("/api/events/{id}/moderation", pendingEventId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("status", EventStatus.ACTIVE.name()))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("ACTIVE");

        censorClient.post()
                .uri("/api/events")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "eventName", "Censor Cannot Create",
                        "description", "Desc",
                        "location", "Hall",
                        "dateTime", LocalDateTime.now().plusDays(1).toString(),
                        "status", EventStatus.ACTIVE.name(),
                        "tagNames", List.of()
                ))
                .exchange()
                .expectStatus().isForbidden();
    }

    @Test
    void rejectsAccessTokenWhenUserServiceReportsDeletedDisabledLockedOrRevoked() {
        WebTestClient userClient = clientWithRole(50L, "ordinary_user", Role.USER);
        userClient.get()
                .uri("/api/events")
                .exchange()
                .expectStatus().isOk();

        USER_RESPONSES.remove(50L);
        userClient.get()
                .uri("/api/events")
                .exchange()
                .expectStatus().isUnauthorized();

        registerUserStatus(50L, "ordinary_user", Role.USER, false, false, 0L);
        userClient.get()
                .uri("/api/events")
                .exchange()
                .expectStatus().isUnauthorized();

        registerUserStatus(50L, "ordinary_user", Role.USER, true, true, 0L);
        userClient.get()
                .uri("/api/events")
                .exchange()
                .expectStatus().isUnauthorized();

        registerUserStatus(50L, "ordinary_user", Role.USER, true, false, 1L);
        userClient.get()
                .uri("/api/events")
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void inactiveEventsRejectRegistrationsWaitlistAndReservations() {
        Long pendingEventId = createEvent("Pending Reg Block", EventStatus.PENDING, List.of());
        Long blockedEventId = createEvent("Blocked Reg Block", EventStatus.BLOCKED, List.of());
        Long ticketTypeId = ticketTypeIdByName("STANDARD");
        WebTestClient userClient = clientWithRole(50L, "ordinary_user", Role.USER);
        WebTestClient censorClient = clientWithRole(52L, "event_censor", Role.CENSOR);

        userClient.get()
                .uri("/api/events/{eventId}/seats", pendingEventId)
                .exchange()
                .expectStatus().isForbidden();

        userClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/events")
                        .queryParam("status", EventStatus.PENDING.name())
                        .build())
                .exchange()
                .expectStatus().isForbidden();

        for (Long inactiveId : List.of(pendingEventId, blockedEventId)) {
            userClient.post()
                    .uri("/api/registrations")
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(Map.of(
                            "userId", 50,
                            "eventId", inactiveId,
                            "status", "CONFIRMED"
                    ))
                    .exchange()
                    .expectStatus().isEqualTo(409);

            userClient.post()
                    .uri("/api/ticket-waitlist")
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(Map.of(
                            "userId", 50,
                            "eventId", inactiveId,
                            "ticketTypeId", ticketTypeId,
                            "status", "WAITING"
                    ))
                    .exchange()
                    .expectStatus().isEqualTo(409);

            webTestClient.post()
                    .uri("/internal/events/reservations")
                    .header(JwtSupport.INTERNAL_TOKEN_HEADER, "test-internal-token")
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(Map.of(
                            "eventId", inactiveId,
                            "ticketTypeId", ticketTypeId,
                            "quantity", 1
                    ))
                    .exchange()
                    .expectStatus().isEqualTo(409);
        }

        censorClient.put()
                .uri("/api/events/{id}/moderation", pendingEventId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("status", EventStatus.PENDING.name()))
                .exchange()
                .expectStatus().isEqualTo(409);

        censorClient.put()
                .uri("/api/events/{id}/moderation", pendingEventId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("status", EventStatus.BLOCKED.name()))
                .exchange()
                .expectStatus().isBadRequest();
    }

    @Test
    @SuppressWarnings("unchecked")
    void registrationsAndWaitlistEnforceRoleSeparationOwnershipAndStatusTransitions() {
        Long activeEventId = createEvent("User Only Event", EventStatus.ACTIVE, List.of());
        Long ticketTypeId = ticketTypeIdByName("STANDARD");
        WebTestClient userClient = clientWithRole(50L, "ordinary_user", Role.USER);
        WebTestClient otherUserClient = clientWithRole(999L, "other_user", Role.USER);
        WebTestClient adminClient = clientWithRole(51L, "catalog_admin", Role.ADMIN);
        WebTestClient censorClient = clientWithRole(52L, "event_censor", Role.CENSOR);

        Map<String, Object> createdReg = userClient.post()
                .uri("/api/registrations")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("userId", 50, "eventId", activeEventId, "status", "CONFIRMED"))
                .exchange()
                .expectStatus().isCreated()
                .expectBody(Map.class)
                .returnResult()
                .getResponseBody();
        assertThat(createdReg).isNotNull();
        Long registrationId = ((Number) createdReg.get("id")).longValue();

        Map<String, Object> createdWaitlist = userClient.post()
                .uri("/api/ticket-waitlist")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "userId", 50,
                        "eventId", activeEventId,
                        "ticketTypeId", ticketTypeId,
                        "status", "WAITING"
                ))
                .exchange()
                .expectStatus().isCreated()
                .expectBody(Map.class)
                .returnResult()
                .getResponseBody();
        assertThat(createdWaitlist).isNotNull();
        Long waitlistId = ((Number) createdWaitlist.get("id")).longValue();

        // ADMIN и CENSOR не имеют доступа ни к каким операциям registrations и ticket-waitlist
        for (WebTestClient forbiddenRoleClient : List.of(adminClient, censorClient)) {
            forbiddenRoleClient.get().uri("/api/registrations").exchange().expectStatus().isForbidden();
            forbiddenRoleClient.get().uri("/api/registrations/{id}", registrationId).exchange().expectStatus().isForbidden();
            forbiddenRoleClient.put()
                    .uri("/api/registrations/{id}", registrationId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(Map.of("status", "CANCELED"))
                    .exchange()
                    .expectStatus().isForbidden();
            forbiddenRoleClient.delete().uri("/api/registrations/{id}", registrationId).exchange().expectStatus().isForbidden();

            forbiddenRoleClient.post()
                    .uri("/api/ticket-waitlist")
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(Map.of(
                            "userId", 51,
                            "eventId", activeEventId,
                            "ticketTypeId", ticketTypeId,
                            "status", "WAITING"
                    ))
                    .exchange()
                    .expectStatus().isForbidden();
            forbiddenRoleClient.get().uri("/api/ticket-waitlist").exchange().expectStatus().isForbidden();
            forbiddenRoleClient.get().uri("/api/ticket-waitlist/{id}", waitlistId).exchange().expectStatus().isForbidden();
            forbiddenRoleClient.put()
                    .uri("/api/ticket-waitlist/{id}", waitlistId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(Map.of("status", "CANCELLED"))
                    .exchange()
                    .expectStatus().isForbidden();
            forbiddenRoleClient.delete().uri("/api/ticket-waitlist/{id}", waitlistId).exchange().expectStatus().isForbidden();
        }

        // Чужой USER не может создавать, читать по фильтру/id, менять или удалять чужие записи
        otherUserClient.post()
                .uri("/api/registrations")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("userId", 50, "eventId", activeEventId, "status", "CONFIRMED"))
                .exchange()
                .expectStatus().isForbidden();
        otherUserClient.get()
                .uri(uriBuilder -> uriBuilder.path("/api/registrations").queryParam("userId", 50).build())
                .exchange()
                .expectStatus().isForbidden();
        otherUserClient.put()
                .uri("/api/registrations/{id}", registrationId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("status", "CANCELED"))
                .exchange()
                .expectStatus().isForbidden();
        otherUserClient.delete()
                .uri("/api/registrations/{id}", registrationId)
                .exchange()
                .expectStatus().isForbidden();

        otherUserClient.post()
                .uri("/api/ticket-waitlist")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "userId", 50,
                        "eventId", activeEventId,
                        "ticketTypeId", ticketTypeId,
                        "status", "WAITING"
                ))
                .exchange()
                .expectStatus().isForbidden();
        otherUserClient.get()
                .uri(uriBuilder -> uriBuilder.path("/api/ticket-waitlist").queryParam("userId", 50).build())
                .exchange()
                .expectStatus().isForbidden();
        otherUserClient.get()
                .uri("/api/ticket-waitlist/{id}", waitlistId)
                .exchange()
                .expectStatus().isForbidden();
        otherUserClient.put()
                .uri("/api/ticket-waitlist/{id}", waitlistId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("status", "CANCELLED"))
                .exchange()
                .expectStatus().isForbidden();
        otherUserClient.delete()
                .uri("/api/ticket-waitlist/{id}", waitlistId)
                .exchange()
                .expectStatus().isForbidden();

        // Владелец может смотреть свои списки и отменить заявку (CANCELLED), но не может поставить FULFILLED или WAITING
        userClient.get().uri("/api/registrations").exchange().expectStatus().isOk();
        userClient.get().uri("/api/ticket-waitlist").exchange().expectStatus().isOk();

        userClient.put()
                .uri("/api/ticket-waitlist/{id}", waitlistId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("status", "FULFILLED"))
                .exchange()
                .expectStatus().isForbidden();

        userClient.put()
                .uri("/api/ticket-waitlist/{id}", waitlistId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("status", "WAITING"))
                .exchange()
                .expectStatus().isForbidden();

        userClient.put()
                .uri("/api/ticket-waitlist/{id}", waitlistId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("status", "CANCELLED"))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("CANCELLED");

        // SUPERVISOR может перевести заявку в FULFILLED и удалить её
        webTestClient.put()
                .uri("/api/ticket-waitlist/{id}", waitlistId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("status", "FULFILLED"))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("FULFILLED");

        userClient.put()
                .uri("/api/registrations/{id}", registrationId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("status", "CANCELED"))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("CANCELED");

        userClient.delete()
                .uri("/api/registrations/{id}", registrationId)
                .exchange()
                .expectStatus().isNoContent();

        userClient.delete()
                .uri("/api/ticket-waitlist/{id}", waitlistId)
                .exchange()
                .expectStatus().isNoContent();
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

    @SuppressWarnings("unchecked")
    private Long createEvent(String name, EventStatus status, List<String> tags) {
        Map<String, Object> created = webTestClient.post()
                .uri("/api/events")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "eventName", name,
                        "description", "Description for " + name,
                        "location", "Main Arena",
                        "dateTime", LocalDateTime.now().plusDays(1).toString(),
                        "status", status.name(),
                        "tagNames", tags
                ))
                .exchange()
                .expectStatus().isCreated()
                .expectBody(Map.class)
                .returnResult()
                .getResponseBody();

        assertThat(created).isNotNull();
        return ((Number) created.get("id")).longValue();
    }

    @SuppressWarnings("unchecked")
    private Long ticketTypeIdByName(String typeName) {
        List<Map<String, Object>> ticketTypes = webTestClient.get()
                .uri(uriBuilder -> uriBuilder.path("/api/ticket-types").queryParam("page", 0).queryParam("size", 20).build())
                .exchange()
                .expectStatus().isOk()
                .expectBody(List.class)
                .returnResult()
                .getResponseBody();

        assertThat(ticketTypes).isNotEmpty();
        return ticketTypes.stream()
                .filter(item -> typeName.equals(item.get("typeName")))
                .map(item -> ((Number) item.get("id")).longValue())
                .findFirst()
                .orElseThrow(() -> new AssertionError("Ticket type not found: " + typeName));
    }

    @SuppressWarnings("unchecked")
    private Long createTicketType(String typeName) {
        Map<String, Object> created = webTestClient.post()
                .uri("/api/ticket-types")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of(
                        "typeName", typeName,
                        "price", new BigDecimal("1500.00")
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
