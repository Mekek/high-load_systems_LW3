package ifmo.poster.contracts.user;

import ifmo.poster.contracts.enums.Role;

public record UserDto(
        Long id,
        String userName,
        String email,
        Role role,
        Boolean enabled,
        Boolean locked
) {
    public UserDto(Long id, String userName, String email, Role role) {
        this(id, userName, email, role, Boolean.TRUE, Boolean.FALSE);
    }

    public boolean isActive() {
        return !Boolean.FALSE.equals(enabled) && !Boolean.TRUE.equals(locked);
    }
}
