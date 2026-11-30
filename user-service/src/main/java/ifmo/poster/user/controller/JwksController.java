package ifmo.poster.user.controller;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

@RestController
@RequiredArgsConstructor
public class JwksController {

    private final RSAKey jwtRsaKey;

    @SecurityRequirements
    @GetMapping("/.well-known/jwks.json")
    public Mono<Map<String, Object>> jwks() {
        return Mono.just(new JWKSet(jwtRsaKey).toPublicJWKSet().toJSONObject());
    }
}
