package ifmo.poster.contracts.exception;

/**
 * Базовый тип доменных/бизнес-ошибок приложения.
 * Circuit Breaker и Retry не считают такие исключения failure;
 * fallback пробрасывает их в {@code @RestControllerAdvice}.
 */
public abstract class ApplicationException extends RuntimeException {

    protected ApplicationException(String message) {
        super(message);
    }

    protected ApplicationException(String message, Throwable cause) {
        super(message, cause);
    }
}
