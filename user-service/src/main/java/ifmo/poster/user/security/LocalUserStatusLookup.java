package ifmo.poster.user.security;

import ifmo.poster.contracts.user.UserDto;
import ifmo.poster.user.mapper.UserMapper;
import ifmo.poster.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Узкий порт для JWT-валидации: не тащит JPA в {@code SecurityConfig} напрямую.
 */
@Component
@RequiredArgsConstructor
public class LocalUserStatusLookup {

    private final UserRepository userRepository;

    public UserDto findById(Long id) {
        return userRepository.findById(id)
                .map(UserMapper::toContract)
                .orElse(null);
    }
}
