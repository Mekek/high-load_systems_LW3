package ifmo.poster.order.service;

import ifmo.poster.contracts.user.UserDto;
import ifmo.poster.order.client.ClientFallbackSupport;
import ifmo.poster.order.client.UserClient;
import ifmo.poster.order.config.ClientsProperties;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Service
@RequiredArgsConstructor
public class UserClientService {

    private final UserClient userClient;
    private final ClientsProperties clientsProperties;

    @Retry(name = "userService")
    @CircuitBreaker(name = "userService", fallbackMethod = "getByIdFallback")
    public Mono<UserDto> getById(Long userId) {
        return Mono.fromCallable(() -> userClient.getById(userId))
                .subscribeOn(Schedulers.boundedElastic());
    }

    private Mono<UserDto> getByIdFallback(Long userId, Throwable cause) {
        return ClientFallbackSupport.unavailableOrPropagate(
                clientsProperties.userService().serviceId(),
                "userId=" + userId,
                cause
        );
    }
}
