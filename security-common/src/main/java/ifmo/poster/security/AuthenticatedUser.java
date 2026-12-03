package ifmo.poster.security;

import ifmo.poster.contracts.enums.Role;

public record AuthenticatedUser(Long id, String userName, Role role, long tokenVersion) {

    public AuthenticatedUser(Long id, String userName, Role role) {
        this(id, userName, role, 0L);
    }

    /** Полные права платформы. */
    public boolean isAdmin() {
        return role == Role.ADMIN;
    }

    /** Создание/правка каталога событий, тегов и типов билетов. */
    public boolean canManageCatalog() {
        return role == Role.ADMIN;
    }

    /** Модерация статуса события (ACTIVE / BLOCKED). */
    public boolean canModerate() {
        return role == Role.ADMIN || role == Role.CENSOR;
    }

    /** Просмотр всех событий независимо от статуса (PENDING / BLOCKED / ACTIVE). */
    public boolean canViewAllEvents() {
        return role == Role.ADMIN || role == Role.CENSOR;
    }

    /** Участие в событиях (регистрации и лист ожидания): USER и ADMIN. */
    public boolean canParticipateInEvents() {
        return role == Role.ADMIN || role == Role.USER;
    }

    public boolean owns(Long userId) {
        return id != null && id.equals(userId);
    }
}
