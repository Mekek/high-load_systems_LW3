package ifmo.poster.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import ifmo.poster.contracts.enums.OrderStatus;
import ifmo.poster.contracts.enums.Role;
import ifmo.poster.security.AuthenticatedUser;
import ifmo.poster.security.JwtSupport;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.http.MediaType;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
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
class OrderFeignContractIT {

    private static final RSAKey TEST_RSA_KEY = JwtSupport.generateRsaKey("feign-jwks-test-key");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse(PostgresTestImage.resolve())
    );

    static MockWebServer userService;
    static MockWebServer eventService;
    static MockWebServer jwksServer;

    @BeforeAll
    static void startServers() throws IOException {
        userService = new MockWebServer();
        eventService = new MockWebServer();
        jwksServer = new MockWebServer();
        userService.start();
        eventService.start();
        jwksServer.start();
        String jwksJson = new JWKSet(TEST_RSA_KEY).toPublicJWKSet().toString();
        jwksServer.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                if ("/.well-known/jwks.json".equals(request.getPath())) {
                    return jsonResponse(200, jwksJson);
                }
                if ("/internal/users/1".equals(request.getPath())
                        && "test-internal-token".equals(request.getHeader(JwtSupport.INTERNAL_TOKEN_HEADER))) {
                    return jsonResponse(200, """
                            {"id":1,"userName":"test-supervisor","email":"sup@example.com","role":"SUPERVISOR","enabled":true,"locked":false,"tokenVersion":0}
                            """);
                }
                return new MockResponse().setResponseCode(404);
            }
        });
    }

    @AfterAll
    static void stopServers() throws IOException {
        userService.shutdown();
        eventService.shutdown();
        jwksServer.shutdown();
    }

    /** Порты MockWebServer известны только после старта — в YAML заранее не прописать. */
    @DynamicPropertySource
    static void mockDownstreamUrls(DynamicPropertyRegistry registry) {
        registry.add("clients.user-service.url", () -> userService.url("/").toString().replaceAll("/$", ""));
        registry.add("clients.event-service.url", () -> eventService.url("/").toString().replaceAll("/$", ""));
        registry.add("security.jwt.jwk-set-uri", () -> jwksServer.url("/.well-known/jwks.json").toString());
        registry.add("security.internal.user-service-url", () -> jwksServer.url("/").toString().replaceAll("/$", ""));
    }

    @Autowired
    WebTestClient webTestClient;

    @BeforeEach
    void authorizeAsSupervisor() {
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
    void createAndCancelOrderUsesFeignContractsAgainstDownstreamServices() throws Exception {
        String reservationId = UUID.randomUUID().toString();

        userService.enqueue(jsonResponse(200, """
                {
                  "id": 1,
                  "userName": "buyer01",
                  "email": "buyer@example.com",
                  "role": "USER",
                  "enabled": true,
                  "locked": false
                }
                """));
        eventService.enqueue(jsonResponse(200, """
                {
                  "id": 10,
                  "name": "Show",
                  "location": "Arena",
                  "dateTime": "2030-01-15T19:00:00",
                  "status": "ACTIVE"
                }
                """));
        eventService.enqueue(jsonResponse(201, """
                {
                  "reservationId": "%s",
                  "eventId": 10,
                  "ticketTypeId": 1,
                  "quantity": 2,
                  "unitPrice": 2000.00,
                  "ticketIds": [100, 101]
                }
                """.formatted(reservationId)));
        eventService.enqueue(new MockResponse().setResponseCode(204));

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

        RecordedRequest userRequest = userService.takeRequest(5, TimeUnit.SECONDS);
        assertThat(userRequest).isNotNull();
        assertThat(userRequest.getMethod()).isEqualTo("GET");
        assertThat(userRequest.getPath()).isEqualTo("/internal/users/1");
        assertThat(userRequest.getHeader(JwtSupport.INTERNAL_TOKEN_HEADER)).isEqualTo("test-internal-token");

        RecordedRequest eventGet = eventService.takeRequest(5, TimeUnit.SECONDS);
        assertThat(eventGet).isNotNull();
        assertThat(eventGet.getPath()).isEqualTo("/internal/events/10");
        assertThat(eventGet.getHeader(JwtSupport.INTERNAL_TOKEN_HEADER)).isEqualTo("test-internal-token");

        RecordedRequest reserve = eventService.takeRequest(5, TimeUnit.SECONDS);
        assertThat(reserve).isNotNull();
        assertThat(reserve.getMethod()).isEqualTo("POST");
        assertThat(reserve.getPath()).isEqualTo("/internal/events/reservations");
        assertThat(reserve.getHeader(JwtSupport.INTERNAL_TOKEN_HEADER)).isEqualTo("test-internal-token");
        assertThat(reserve.getBody().readUtf8()).contains("\"eventId\":10").contains("\"quantity\":2");

        userService.enqueue(jsonResponse(200, """
                {
                  "id": 1,
                  "userName": "buyer01",
                  "email": "buyer@example.com",
                  "role": "USER",
                  "enabled": true,
                  "locked": false,
                  "tokenVersion": 0
                }
                """));

        webTestClient.put()
                .uri("/api/orders/{id}/status", orderId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("status", OrderStatus.CANCELLED.name()))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("CANCELLED");

        RecordedRequest cancelUserCheck = userService.takeRequest(5, TimeUnit.SECONDS);
        assertThat(cancelUserCheck).isNotNull();
        assertThat(cancelUserCheck.getMethod()).isEqualTo("GET");
        assertThat(cancelUserCheck.getPath()).isEqualTo("/internal/users/1");
        assertThat(cancelUserCheck.getHeader(JwtSupport.INTERNAL_TOKEN_HEADER)).isEqualTo("test-internal-token");

        RecordedRequest cancel = eventService.takeRequest(5, TimeUnit.SECONDS);
        assertThat(cancel).isNotNull();
        assertThat(cancel.getMethod()).isEqualTo("DELETE");
        assertThat(cancel.getPath()).isEqualTo("/internal/events/reservations/" + reservationId);
        assertThat(cancel.getHeader(JwtSupport.INTERNAL_TOKEN_HEADER)).isEqualTo("test-internal-token");
    }

    private static MockResponse jsonResponse(int code, String body) {
        return new MockResponse()
                .setResponseCode(code)
                .addHeader("Content-Type", "application/json")
                .setBody(body);
    }
}
