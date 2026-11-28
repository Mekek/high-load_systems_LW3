package ifmo.poster.order.client;

import ifmo.poster.contracts.exception.ApplicationException;
import ifmo.poster.order.exception.ServiceUnavailableException;
import reactor.core.publisher.Mono;

/**
 * Fallback Circuit Breaker: бизнес-ошибки пробрасываем,
 * инфраструктурные оборачиваем в {@link ServiceUnavailableException} с именем сервиса.
 */
public final class ClientFallbackSupport {

    private ClientFallbackSupport() {
        throw new AssertionError("Suppress default constructor for noninstantiability");
    }

    public static <T> Mono<T> unavailableOrPropagate(String serviceName, String context, Throwable cause) {
        ApplicationException business = ApplicationExceptions.findApplicationException(cause);
        if (business != null) {
            return Mono.error(business);
        }
        return Mono.error(new ServiceUnavailableException(serviceName, context, cause));
    }
}
