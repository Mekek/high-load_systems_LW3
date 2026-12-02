package ifmo.poster.contracts.user;

import ifmo.poster.contracts.enums.Role;

public record UserDto(
        Long id,
        String userName,
        String email,
        Role role,
        Boolean enabled,
        Boolean locked,
        Long tokenVersion
) {
    public UserDto(Long id, String userName, String email, Role role) {
        this(id, userName, email, role, Boolean.TRUE, Boolean.FALSE, 0L);
    }

    public UserDto(Long id, String userName, String email, Role role, Boolean enabled, Boolean locked) {
        this(id, userName, email, role, enabled, locked, 0L);
    }

    public boolean isActive() {
        return !Boolean.FALSE.equals(enabled) && !Boolean.TRUE.equals(locked);
    }

    public long resolvedTokenVersion() {
        return tokenVersion == null ? 0L : tokenVersion;
    }
}
