package ifmo.poster.user.dto;

import jakarta.validation.constraints.NotNull;

public record UpdateUserStatusRequest(
        @NotNull Boolean enabled,
        @NotNull Boolean locked
) {
}
