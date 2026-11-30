package ifmo.poster.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.cloud.gateway.config.GatewayProperties;
import org.springframework.cloud.gateway.config.GlobalCorsProperties;
import org.springframework.web.cors.CorsConfiguration;

class GatewayRoutesConfigurationTest {

    @Test
    void currentGatewayPrefixBindsExplicitRoute() {
        MapConfigurationPropertySource source = new MapConfigurationPropertySource(Map.of(
                "spring.cloud.gateway.server.webflux.routes[0].id", "event-service",
                "spring.cloud.gateway.server.webflux.routes[0].uri", "lb://event-service",
                "spring.cloud.gateway.server.webflux.routes[0].predicates[0]", "Path=/api/events/**"
        ));

        GatewayProperties properties = new Binder(source)
                .bind("spring.cloud.gateway.server.webflux", Bindable.of(GatewayProperties.class))
                .get();

        assertThat(properties.getRoutes()).hasSize(1);
        assertThat(properties.getRoutes().getFirst().getId()).isEqualTo("event-service");
        assertThat(properties.getRoutes().getFirst().getUri().toString())
                .isEqualTo("lb://event-service");
    }

    @Test
    void globalCorsBindsExplicitOriginsAndHeadersWithoutWildcard() throws Exception {
        MapConfigurationPropertySource source = new MapConfigurationPropertySource(Map.of(
                "spring.cloud.gateway.server.webflux.globalcors.cors-configurations.[/**].allowed-origins",
                "http://localhost:8080,http://localhost:3000",
                "spring.cloud.gateway.server.webflux.globalcors.cors-configurations.[/**].allowed-methods",
                "GET,POST,PUT,DELETE,OPTIONS",
                "spring.cloud.gateway.server.webflux.globalcors.cors-configurations.[/**].allowed-headers",
                "Authorization,Content-Type,X-Request-Id",
                "spring.cloud.gateway.server.webflux.globalcors.cors-configurations.[/**].allow-credentials",
                "true"
        ));

        GlobalCorsProperties corsProperties = new Binder(source)
                .bind("spring.cloud.gateway.server.webflux.globalcors", Bindable.of(GlobalCorsProperties.class))
                .get();

        CorsConfiguration config = corsProperties.getCorsConfigurations().get("/**");
        assertThat(config).isNotNull();
        assertThat(config.getAllowedOrigins()).containsExactly("http://localhost:8080", "http://localhost:3000");
        assertThat(config.getAllowedOriginPatterns()).isNullOrEmpty();
        assertThat(config.getAllowedHeaders()).containsExactly("Authorization", "Content-Type", "X-Request-Id");
        assertThat(config.getAllowCredentials()).isTrue();

        String gatewayConfig = Files.readString(Path.of("../config-repo/api-gateway/application.yml"));
        assertThat(gatewayConfig).doesNotContain("allowedOriginPatterns: \"*\"");
        assertThat(gatewayConfig).doesNotContain("allowedHeaders: \"*\"");
        assertThat(gatewayConfig).contains("/.well-known/jwks.json");
    }
}
