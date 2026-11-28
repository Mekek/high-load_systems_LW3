package ifmo.poster.order.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Идентификаторы удалённых сервисов (Eureka / Feign {@code name}) и опциональные прямые URL.
 */
@ConfigurationProperties(prefix = "clients")
public record ClientsProperties(
        ServiceClient userService,
        ServiceClient eventService
) {
    public record ServiceClient(
            String serviceId,
            String url
    ) {
    }
}
