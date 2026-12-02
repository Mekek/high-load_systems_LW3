package ifmo.poster.security;

import ifmo.poster.contracts.user.UserDto;
import java.time.Duration;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

public class RemoteUserStatusValidator {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(2);

    private final WebClient webClient;
    private final String internalToken;
    private final boolean enabled;

    public RemoteUserStatusValidator(
            WebClient.Builder webClientBuilder,
            String userServiceUrl,
            String internalToken,
            boolean enabled
    ) {
        if (enabled && (userServiceUrl == null || userServiceUrl.isBlank())) {
            throw new IllegalStateException("security.internal.user-service-url не должен быть пустым");
        }
        this.webClient = webClientBuilder
                .baseUrl(userServiceUrl == null ? "" : userServiceUrl)
                .build();
        this.internalToken = internalToken;
        this.enabled = enabled;
    }

    public Mono<Void> validate(AuthenticatedUser actor) {
        if (!enabled) {
            return Mono.empty();
        }
        return webClient.get()
                .uri("/internal/users/{id}", actor.id())
                .header(JwtSupport.INTERNAL_TOKEN_HEADER, internalToken)
                .exchangeToMono(response -> {
                    if (response.statusCode().is2xxSuccessful()) {
                        return response.bodyToMono(UserDto.class)
                                .switchIfEmpty(Mono.error(new InvalidBearerTokenException(
                                        "Учётная запись не найдена или удалена"
                                )))
                                .doOnNext(user -> JwtSupport.validateActiveUser(actor, user))
                                .then();
                    }
                    if (response.statusCode().value() == HttpStatus.NOT_FOUND.value()) {
                        return response.releaseBody()
                                .then(Mono.error(new InvalidBearerTokenException(
                                        "Учётная запись не найдена или удалена"
                                )));
                    }
                    return response.releaseBody()
                            .then(Mono.error(new InvalidBearerTokenException(
                                    "Не удалось подтвердить статус учётной записи"
                            )));
                })
                .timeout(REQUEST_TIMEOUT)
                .onErrorMap(
                        ex -> !(ex instanceof InvalidBearerTokenException),
                        ex -> new InvalidBearerTokenException("Не удалось подтвердить статус учётной записи", ex)
                );
    }
}
