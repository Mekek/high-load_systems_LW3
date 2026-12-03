package ifmo.poster.security;

import ifmo.poster.contracts.enums.EventStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

public class AccessGuard {

    public boolean owns(Long userId, Authentication authentication) {
        AuthenticatedUser actor = resolveActor(authentication);
        return actor != null && actor.owns(userId);
    }

    public boolean isAdminOrOwns(Long userId, Authentication authentication) {
        AuthenticatedUser actor = resolveActor(authentication);
        return actor != null && (actor.isAdmin() || actor.owns(userId));
    }

    public boolean canManageCatalog(Authentication authentication) {
        AuthenticatedUser actor = resolveActor(authentication);
        return actor != null && actor.canManageCatalog();
    }

    public boolean canModerate(Authentication authentication) {
        AuthenticatedUser actor = resolveActor(authentication);
        return actor != null && actor.canModerate();
    }

    public boolean canViewEvent(EventStatus status, Authentication authentication) {
        AuthenticatedUser actor = resolveActor(authentication);
        return actor != null && (actor.canViewAllEvents() || status == EventStatus.ACTIVE);
    }

    public boolean canFilterEventStatus(EventStatus status, Authentication authentication) {
        AuthenticatedUser actor = resolveActor(authentication);
        return actor != null && (actor.canViewAllEvents() || status == null || status == EventStatus.ACTIVE);
    }

    public boolean canParticipateInEvents(Authentication authentication) {
        AuthenticatedUser actor = resolveActor(authentication);
        return actor != null && actor.canParticipateInEvents();
    }

    public boolean canManageParticipantRecord(Long userId, Authentication authentication) {
        AuthenticatedUser actor = resolveActor(authentication);
        return actor != null
                && actor.canParticipateInEvents()
                && (actor.isAdmin() || actor.owns(userId));
    }

    public boolean canFilterParticipantRecords(Long userId, Authentication authentication) {
        AuthenticatedUser actor = resolveActor(authentication);
        return actor != null
                && actor.canParticipateInEvents()
                && (actor.isAdmin() || userId == null || actor.owns(userId));
    }

    private static AuthenticatedUser resolveActor(Authentication authentication) {
        if (!(authentication instanceof JwtAuthenticationToken jwtAuthentication)) {
            return null;
        }
        return JwtSupport.authenticatedUser(jwtAuthentication.getToken());
    }
}
