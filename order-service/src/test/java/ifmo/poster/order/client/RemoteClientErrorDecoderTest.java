package ifmo.poster.order.client;

import static org.assertj.core.api.Assertions.assertThat;

import feign.Request;
import feign.Response;
import feign.codec.ErrorDecoder;
import ifmo.poster.contracts.exception.ConflictException;
import ifmo.poster.contracts.exception.ResourceNotFoundException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import org.junit.jupiter.api.Test;

class RemoteClientErrorDecoderTest {

    private final RemoteClientErrorDecoder decoder =
            new RemoteClientErrorDecoder(new ErrorDecoder.Default());

    @Test
    void maps404ToResourceNotFound() {
        Exception exception = decoder.decode("UserClient#getById", response(404));
        assertThat(exception).isInstanceOf(ResourceNotFoundException.class);
        assertThat(exception.getMessage()).contains("UserClient#getById");
    }

    @Test
    void maps409ToConflict() {
        Exception exception = decoder.decode("EventClient#reserve", response(409));
        assertThat(exception).isInstanceOf(ConflictException.class);
        assertThat(exception.getMessage()).contains("EventClient#reserve");
    }

    @Test
    void keepsDefaultDecoderForOtherStatuses() {
        Exception exception = decoder.decode("UserClient#getById", response(500));
        assertThat(exception).isNotInstanceOf(ResourceNotFoundException.class);
        assertThat(exception).isNotInstanceOf(ConflictException.class);
    }

    private static Response response(int status) {
        Request request = Request.create(
                Request.HttpMethod.GET,
                "/internal/test",
                Collections.emptyMap(),
                null,
                StandardCharsets.UTF_8,
                null
        );
        return Response.builder()
                .status(status)
                .reason("test")
                .request(request)
                .headers(Collections.emptyMap())
                .build();
    }
}
