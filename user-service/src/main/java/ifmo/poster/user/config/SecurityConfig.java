package ifmo.poster.user.config;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import ifmo.poster.contracts.user.UserDto;
import ifmo.poster.security.AccessGuard;
import ifmo.poster.security.JwtSupport;
import ifmo.poster.security.SecurityErrorHandlers;
import ifmo.poster.user.mapper.UserMapper;
import ifmo.poster.user.repository.UserRepository;
import java.security.interfaces.RSAPublicKey;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.method.configuration.EnableReactiveMethodSecurity;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Configuration
@EnableWebFluxSecurity
@EnableReactiveMethodSecurity
public class SecurityConfig {

    @Bean
    SecurityWebFilterChain securityWebFilterChain(
            ServerHttpSecurity http,
            UserRepository userRepository,
            @Value("${security.internal.token}") String internalToken
    ) {
        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                .authorizeExchange(exchange -> exchange
                        .pathMatchers(HttpMethod.POST, "/api/auth/login", "/api/auth/refresh", "/api/auth/logout")
                        .permitAll()
                        .pathMatchers(HttpMethod.GET, "/.well-known/jwks.json").permitAll()
                        .pathMatchers("/actuator/health", "/v3/api-docs/**", "/swagger-ui/**", "/webjars/**")
                        .permitAll()
                        .pathMatchers("/internal/**").access(JwtSupport.internalServiceAccess(internalToken))
                        .pathMatchers(HttpMethod.GET, "/api/users/me").authenticated()
                        .pathMatchers(HttpMethod.PUT, "/api/users/me/password").authenticated()
                        .pathMatchers(HttpMethod.POST, "/api/users", "/api/users/bulk").hasRole("SUPERVISOR")
                        .pathMatchers(HttpMethod.PUT, "/api/users/*/status").hasRole("SUPERVISOR")
                        .pathMatchers(HttpMethod.DELETE, "/api/users/**").hasRole("SUPERVISOR")
                        .pathMatchers(HttpMethod.GET, "/api/users").hasRole("SUPERVISOR")
                        .pathMatchers(HttpMethod.GET, "/api/users/*").authenticated()
                        .pathMatchers(HttpMethod.PUT, "/api/users/*").authenticated()
                        .pathMatchers(HttpMethod.POST, "/api/notifications").hasRole("SUPERVISOR")
                        .pathMatchers(HttpMethod.DELETE, "/api/notifications/*").hasRole("SUPERVISOR")
                        .pathMatchers(HttpMethod.GET, "/api/notifications/**").authenticated()
                        .pathMatchers(HttpMethod.PUT, "/api/notifications/*").authenticated()
                        .anyExchange().authenticated())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint(SecurityErrorHandlers.authenticationEntryPoint())
                        .accessDeniedHandler(SecurityErrorHandlers.accessDeniedHandler()))
                .oauth2ResourceServer(resourceServer -> resourceServer
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(JwtSupport.authenticationConverter(actor ->
                                Mono.fromRunnable(() -> {
                                            UserDto current = userRepository.findById(actor.id())
                                                    .map(UserMapper::toContract)
                                                    .orElse(null);
                                            JwtSupport.validateActiveUser(actor, current);
                                        })
                                        .subscribeOn(Schedulers.boundedElastic())
                                        .then()))))
                .build();
    }

    @Bean("accessGuard")
    AccessGuard accessGuard() {
        return new AccessGuard();
    }

    @Bean
    RSAKey jwtRsaKey(
            @Value("${security.jwt.public-key:}") String publicKeyPem,
            @Value("${security.jwt.private-key:}") String privateKeyPem,
            @Value("${security.jwt.key-id:poster-rsa-key}") String keyId
    ) {
        return JwtSupport.loadOrGenerateRsaKey(publicKeyPem, privateKeyPem, keyId);
    }

    @Bean
    JWKSource<SecurityContext> jwkSource(RSAKey rsaKey) {
        return new ImmutableJWKSet<>(new JWKSet(rsaKey));
    }

    @Bean
    ReactiveJwtDecoder jwtDecoder(RSAKey rsaKey) throws com.nimbusds.jose.JOSEException {
        RSAPublicKey publicKey = rsaKey.toRSAPublicKey();
        return JwtSupport.decoder(publicKey);
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    AuthenticationManager authenticationManager(
            UserDetailsService userDetailsService,
            PasswordEncoder passwordEncoder
    ) {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(userDetailsService);
        provider.setPasswordEncoder(passwordEncoder);
        return new ProviderManager(provider);
    }

    @Bean
    JwtEncoder jwtEncoder(JWKSource<SecurityContext> jwkSource) {
        return new NimbusJwtEncoder(jwkSource);
    }
}
