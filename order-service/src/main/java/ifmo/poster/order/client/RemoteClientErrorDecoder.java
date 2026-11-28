package ifmo.poster.order.client;

import feign.Response;
import feign.codec.ErrorDecoder;
import ifmo.poster.contracts.exception.ConflictException;
import ifmo.poster.contracts.exception.ResourceNotFoundException;

/**
 * Маппинг HTTP-статусов удалённых сервисов в доменные исключения до Circuit Breaker.
 * Делегат для прочих статусов передаётся снаружи (обычно {@link ErrorDecoder.Default}).
 */
public class RemoteClientErrorDecoder implements ErrorDecoder {

    private final ErrorDecoder defaultDecoder;

    public RemoteClientErrorDecoder(ErrorDecoder defaultDecoder) {
        this.defaultDecoder = defaultDecoder;
    }

    @Override
    public Exception decode(String methodKey, Response response) {
        int status = response.status();
        if (status == 404) {
            return new ResourceNotFoundException("Удалённый ресурс не найден: " + methodKey);
        }
        if (status == 409) {
            return new ConflictException("Конфликт на удалённом сервисе: " + methodKey);
        }
        return defaultDecoder.decode(methodKey, response);
    }
}
