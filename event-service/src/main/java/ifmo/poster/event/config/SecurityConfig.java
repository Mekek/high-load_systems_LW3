package ifmo.poster.event.config;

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
    SecurityWebFilterChain securityWebFilterChain(
            ServerHttpSecurity http,
            @Value("${security.internal.token}") String internalToken
    ) {
        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                .authorizeExchange(exchange -> exchange
                        .pathMatchers("/actuator/health", "/v3/api-docs/**", "/swagger-ui/**", "/webjars/**")
                        .permitAll()
                        .pathMatchers("/internal/**").access(JwtSupport.internalServiceAccess(internalToken))
                        .pathMatchers(HttpMethod.DELETE, "/api/events/data").hasRole("SUPERVISOR")
                        .pathMatchers(HttpMethod.PUT, "/api/events/*/moderation").hasAnyRole("CENSOR", "SUPERVISOR")
                        .pathMatchers(HttpMethod.POST, "/api/events", "/api/events/bulk",
                                "/api/tags", "/api/ticket-types").hasAnyRole("ADMIN", "SUPERVISOR")
                        .pathMatchers(HttpMethod.PUT, "/api/events/*", "/api/tags/*", "/api/ticket-types/*")
                        .hasAnyRole("ADMIN", "SUPERVISOR")
                        .pathMatchers(HttpMethod.DELETE, "/api/events/*", "/api/tags/*", "/api/ticket-types/*")
                        .hasAnyRole("ADMIN", "SUPERVISOR")
                        .pathMatchers(HttpMethod.GET, "/api/events/**", "/api/tags/**", "/api/ticket-types/**")
                        .authenticated()
                        .pathMatchers(HttpMethod.POST, "/api/registrations", "/api/ticket-waitlist")
                        .hasAnyRole("USER", "SUPERVISOR")
                        .pathMatchers("/api/registrations/**", "/api/ticket-waitlist/**").authenticated()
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
