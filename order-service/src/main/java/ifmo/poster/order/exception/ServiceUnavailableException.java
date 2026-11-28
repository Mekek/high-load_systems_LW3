package ifmo.poster.order.exception;

public class ServiceUnavailableException extends RuntimeException {

    private final String serviceName;

    public ServiceUnavailableException(String serviceName, String context, Throwable cause) {
        super(buildMessage(serviceName, context), cause);
        this.serviceName = serviceName;
    }

    public String getServiceName() {
        return serviceName;
    }

    private static String buildMessage(String serviceName, String context) {
        if (context == null || context.isBlank()) {
            return "Зависимый сервис недоступен: " + serviceName;
        }
        return "Зависимый сервис недоступен: " + serviceName + ". " + context;
    }
}
