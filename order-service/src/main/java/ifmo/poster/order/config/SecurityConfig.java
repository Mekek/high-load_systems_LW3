package ifmo.poster.order.config;

import ifmo.poster.security.AccessGuard;
import ifmo.poster.security.JwtSupport;
import ifmo.poster.security.SecurityErrorHandlers;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableReactiveMethodSecurity;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;

@Configuration
@EnableWebFluxSecurity
@EnableReactiveMethodSecurity
public class SecurityConfig {

    @Bean
    SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http) {
        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                .authorizeExchange(exchange -> exchange
                        .pathMatchers("/actuator/health", "/v3/api-docs/**", "/swagger-ui/**", "/webjars/**")
                        .permitAll()
                        .pathMatchers(HttpMethod.POST, "/api/orders/bulk").hasRole("SUPERVISOR")
                        .pathMatchers(HttpMethod.DELETE, "/api/orders/data").hasRole("SUPERVISOR")
                        .pathMatchers(HttpMethod.POST, "/api/orders").hasAnyRole("USER", "SUPERVISOR")
                        .pathMatchers(HttpMethod.PUT, "/api/orders/*/status").authenticated()
                        .pathMatchers(HttpMethod.GET, "/api/orders/**", "/api/tickets/**").authenticated()
                        .anyExchange().authenticated())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint(SecurityErrorHandlers.authenticationEntryPoint())
                        .accessDeniedHandler(SecurityErrorHandlers.accessDeniedHandler()))
                .oauth2ResourceServer(resourceServer -> resourceServer
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(JwtSupport.authenticationConverter())))
                .build();
    }

    @Bean("accessGuard")
    AccessGuard accessGuard() {
        return new AccessGuard();
    }

    @Bean
    ReactiveJwtDecoder jwtDecoder(
            @Value("${security.jwt.jwk-set-uri:}") String jwkSetUri,
            @Value("${security.jwt.public-key:}") String publicKeyPem
    ) {
        return JwtSupport.resourceServerDecoder(jwkSetUri, publicKeyPem);
    }
}
