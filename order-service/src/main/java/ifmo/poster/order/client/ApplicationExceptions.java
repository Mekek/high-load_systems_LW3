package ifmo.poster.order.client;

import ifmo.poster.contracts.exception.ApplicationException;

public final class ApplicationExceptions {

    private ApplicationExceptions() {
        throw new AssertionError("Suppress default constructor for noninstantiability");
    }

    /**
     * Infra/failure for Resilience4j: всё, что не является доменной {@link ApplicationException}.
     */
    public static boolean isFailure(Throwable throwable) {
        return findApplicationException(throwable) == null;
    }

    public static ApplicationException findApplicationException(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof ApplicationException applicationException) {
                return applicationException;
            }
            current = current.getCause();
        }
        return null;
    }
}
