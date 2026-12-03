package ifmo.poster.contracts.user;

import ifmo.poster.contracts.enums.Role;

/**
 * Межсервисный снимок пользователя для RBAC/ABAC и проверки JWT.
 * Поля статуса — примитивы, как в {@code UserDetails#isEnabled}/{@code isAccountNonLocked}
 * и в JPA-сущности: контракт всегда полный, без nullable-флагов.
 */
public record UserDto(
        Long id,
        String userName,
        String email,
        Role role,
        boolean enabled,
        boolean locked,
        long tokenVersion
) {
    public UserDto(Long id, String userName, String email, Role role) {
        this(id, userName, email, role, true, false, 0L);
    }

    public UserDto(Long id, String userName, String email, Role role, boolean enabled, boolean locked) {
        this(id, userName, email, role, enabled, locked, 0L);
    }

    /** Активен для бизнес-операций (заказ и т.п.): включён и не заблокирован. */
    public boolean isActive() {
        return enabled && !locked;
    }
}
