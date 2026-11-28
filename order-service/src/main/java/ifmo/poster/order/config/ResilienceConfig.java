package ifmo.poster.order.config;

import ifmo.poster.contracts.exception.ApplicationException;
import ifmo.poster.order.client.ApplicationExceptions;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.common.circuitbreaker.configuration.CircuitBreakerConfigCustomizer;
import io.github.resilience4j.common.retry.configuration.RetryConfigCustomizer;
import io.github.resilience4j.retry.RetryConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Circuit Breaker / Retry: один базовый тип {@link ApplicationException} вместо списков классов в YAML.
 * Бизнес-ошибки не открывают circuit и не ретраятся.
 */
@Configuration
public class ResilienceConfig {

    @Bean
    public CircuitBreakerConfigCustomizer userServiceCircuitBreakerCustomizer() {
        return CircuitBreakerConfigCustomizer.of("userService", this::configureCircuitBreaker);
    }

    @Bean
    public CircuitBreakerConfigCustomizer eventServiceCircuitBreakerCustomizer() {
        return CircuitBreakerConfigCustomizer.of("eventService", this::configureCircuitBreaker);
    }

    @Bean
    public RetryConfigCustomizer userServiceRetryCustomizer() {
        return RetryConfigCustomizer.of("userService", this::configureRetry);
    }

    @Bean
    public RetryConfigCustomizer eventServiceRetryCustomizer() {
        return RetryConfigCustomizer.of("eventService", this::configureRetry);
    }

    private void configureCircuitBreaker(CircuitBreakerConfig.Builder builder) {
        builder.ignoreExceptions(ApplicationException.class)
                .recordException(ApplicationExceptions::isFailure);
    }

    private void configureRetry(RetryConfig.Builder builder) {
        builder.ignoreExceptions(ApplicationException.class);
    }
}
