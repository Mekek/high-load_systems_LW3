package ifmo.poster.order.service;

import static org.assertj.core.api.Assertions.assertThat;

import ifmo.poster.contracts.exception.ResourceNotFoundException;
import ifmo.poster.order.client.UserClient;
import ifmo.poster.order.config.ClientsProperties;
import ifmo.poster.order.config.ResilienceConfig;
import ifmo.poster.order.exception.ServiceUnavailableException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.liquibase.autoconfigure.LiquibaseAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import reactor.test.StepVerifier;

@SpringBootTest(
        classes = ResilienceIntegrationTest.TestApplication.class,
        properties = {
                "spring.cloud.config.enabled=false",
                "eureka.client.enabled=false",
                "spring.cloud.discovery.enabled=false",
                "clients.user-service.service-id=user-service",
                "clients.event-service.service-id=event-service",
                "resilience4j.retry.instances.userService.maxAttempts=2",
                "resilience4j.retry.instances.userService.waitDuration=1ms"
        }
)
class ResilienceIntegrationTest {

    @Autowired
    private UserClientService service;

    @Autowired
    private ClientsProperties clientsProperties;

    @Autowired
    private AtomicInteger calls;

    @Test
    void convertsInfraFailureToServiceUnavailableWithServiceName() {
        String expectedServiceId = clientsProperties.userService().serviceId();

        StepVerifier.create(service.getById(42L))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(ServiceUnavailableException.class);
                    ServiceUnavailableException unavailable = (ServiceUnavailableException) error;
                    assertThat(unavailable.getServiceName()).isEqualTo(expectedServiceId);
                    assertThat(unavailable.getMessage())
                            .contains(expectedServiceId)
                            .contains("userId=42");
                })
                .verify();

        assertThat(calls.get()).isPositive();
    }

    @Test
    void propagatesBusinessNotFoundWithoutRetry() {
        calls.set(0);
        StepVerifier.create(service.getById(0L))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(ResourceNotFoundException.class);
                    assertThat(error.getMessage()).contains("id=0");
                })
                .verify();

        assertThat(calls.get()).isEqualTo(1);
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = {
            DataSourceAutoConfiguration.class,
            HibernateJpaAutoConfiguration.class,
            LiquibaseAutoConfiguration.class
    })
    @EnableConfigurationProperties(ClientsProperties.class)
    @Import({UserClientService.class, ResilienceConfig.class})
    static class TestApplication {

        @Bean
        AtomicInteger calls() {
            return new AtomicInteger();
        }

        @Bean
        UserClient userClient(AtomicInteger calls) {
            return userId -> {
                calls.incrementAndGet();
                if (userId != null && userId == 0L) {
                    throw new ResourceNotFoundException("Пользователь не найден: id=" + userId);
                }
                throw new IllegalStateException("user-service is down");
            };
        }
    }
}
