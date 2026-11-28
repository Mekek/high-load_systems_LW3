package ifmo.poster.order.config;

import feign.codec.ErrorDecoder;
import ifmo.poster.order.client.RemoteClientErrorDecoder;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import reactivefeign.client.statushandler.ReactiveStatusHandler;
import reactivefeign.client.statushandler.ReactiveStatusHandlers;

/**
 * Общий маппинг ошибок для OpenFeign и Reactive Feign.
 * <p>
 * {@link ErrorDecoder.Default} Spring сам не подставит: как только появляется свой
 * {@code ErrorDecoder}-бин, автоконфиг Feign с {@code @ConditionalOnMissingBean} его не создаёт.
 */
@Configuration
@EnableConfigurationProperties(ClientsProperties.class)
public class RemoteClientsConfig {

    private static final String FEIGN_DEFAULT_ERROR_DECODER = "feignDefaultErrorDecoder";

    @Bean(name = FEIGN_DEFAULT_ERROR_DECODER)
    public ErrorDecoder feignDefaultErrorDecoder() {
        return new ErrorDecoder.Default();
    }

    @Bean
    @Primary
    public ErrorDecoder remoteClientErrorDecoder(
            @Qualifier(FEIGN_DEFAULT_ERROR_DECODER) ErrorDecoder feignDefaultErrorDecoder
    ) {
        return new RemoteClientErrorDecoder(feignDefaultErrorDecoder);
    }

    @Bean
    public ReactiveStatusHandler reactiveStatusHandler(
            @Qualifier("remoteClientErrorDecoder") ErrorDecoder remoteClientErrorDecoder
    ) {
        return ReactiveStatusHandlers.errorDecoder(remoteClientErrorDecoder);
    }
}
